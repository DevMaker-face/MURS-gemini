package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import android.content.Intent
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.capabilities.swarm.SWARM_DEFAULT_MQTT_HOST
import com.example.capabilities.swarm.SWARM_DEFAULT_MQTT_PORT
import com.example.capabilities.swarm.SWARM_DEFAULT_MQTT_TOPIC_PREFIX
import com.example.capabilities.swarm.SWARM_DEFAULT_RELAY_URL
import com.example.capabilities.swarm.SwarmInboxCategory
import com.example.capabilities.swarm.SwarmPeerStatus
import com.example.capabilities.swarm.SwarmPeerView
import com.example.capabilities.swarm.SwarmRemoteProvider
import com.example.capabilities.swarm.SwarmRuntimeState
import com.example.capabilities.swarm.inboxCategory
import com.example.ui.theme.Aqua
import com.example.ui.theme.AquaInk
import com.example.ui.theme.Bone
import com.example.ui.theme.Copper
import com.example.ui.theme.CopperHot
import com.example.ui.theme.Ink2
import com.example.ui.theme.Line
import com.example.ui.theme.Muted
import com.example.ui.theme.StageMid

private fun formatSas(sas: String): String =
    if (sas.length == 6) "${sas.take(3)} ${sas.drop(3)}" else sas

/**
 * Hoja "Enjambre" (Fase 1): activa el descubrimiento LAN/WiFi de MUR, muestra
 * los pares cercanos con su código de verificación y permite aprobar, revocar,
 * bloquear, desbloquear, probar conexión y enviar mensajes cifrados.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SwarmSheet(
    visible: Boolean,
    state: SwarmRuntimeState,
    onDismiss: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onApprove: (String) -> Unit,
    onRevoke: (String) -> Unit,
    onForget: (String) -> Unit,
    onBlock: (String, String, String) -> Unit,
    onUnblock: (String) -> Unit,
    onPing: (String) -> Unit,
    onSend: (String, String) -> Unit,
    onRenameLocal: (String) -> Unit,
    onToggleDialogue: (Boolean) -> Unit = {},
    onToggleReadPeerAloud: (Boolean) -> Unit = {},
    readPeerAloud: Boolean = false,
    onDialogueAction: (String, String) -> Unit = { _, _ -> },
    onShareProfile: (String) -> Unit = {},
    onChannelAction: (String, String, String) -> Unit = { _, _, _ -> },
    swarmBackgroundContinue: Boolean = false,
    onToggleBackgroundContinue: (Boolean) -> Unit = {},
    voiceSilentMode: Boolean = false,
    onToggleVoiceSilentMode: (Boolean) -> Unit = {},
    onToggleBluetooth: (Boolean) -> Unit = {},
    onToggleRemote: (Boolean) -> Unit = {},
    onSelectRemoteProvider: (SwarmRemoteProvider) -> Unit = {},
    onGoogleSignIn: () -> Unit = {},
    onGoogleSignOut: () -> Unit = {},
    onSaveMqttConfig: (String, String, Boolean, String, String, String) -> Unit = { _, _, _, _, _, _ -> },
    onSaveRelayUrl: (String) -> Unit = {},
    onExportInviteCard: () -> String = { "" },
    onImportInviteCard: (String) -> Unit = {},
    onOpenNetworking: () -> Unit = {},
    networkingPendingCount: Int = 0,
    onListShareableFiles: () -> List<com.example.capabilities.pc.PcFileEntry> = { emptyList() },
    onSendFile: (String, String, String) -> Unit = { _, _, _ -> },
) {
    if (!visible) return

    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var sendToPeerId by remember { mutableStateOf<String?>(null) }
    var sendText by remember { mutableStateOf("") }
    var editingName by remember { mutableStateOf(false) }
    var localName by remember(state.localName) { mutableStateOf(state.localName) }
    var relayUrlInput by remember(state.remoteRelayUrl) {
        mutableStateOf(state.remoteRelayUrl.ifBlank { SWARM_DEFAULT_RELAY_URL })
    }
    var mqttHostInput by remember(state.mqttHost) {
        mutableStateOf(state.mqttHost.ifBlank { SWARM_DEFAULT_MQTT_HOST })
    }
    var mqttPortInput by remember(state.mqttPort) {
        mutableStateOf(state.mqttPort.takeIf { it in 1..65535 }?.toString() ?: SWARM_DEFAULT_MQTT_PORT.toString())
    }
    var mqttTlsInput by remember(state.mqttTls) { mutableStateOf(state.mqttTls) }
    var mqttUserInput by remember(state.mqttUsername) { mutableStateOf(state.mqttUsername) }
    var mqttPassInput by remember { mutableStateOf("") }
    var mqttPrefixInput by remember(state.mqttTopicPrefix) {
        mutableStateOf(state.mqttTopicPrefix.ifBlank { SWARM_DEFAULT_MQTT_TOPIC_PREFIX })
    }
    var importCardInput by remember { mutableStateOf("") }
    var cardCopiedHint by remember { mutableStateOf(false) }
    var filePickerPeer by remember { mutableStateOf<SwarmPeerView?>(null) }
    var fileNoteInput by remember { mutableStateOf("") }
    var shareableFiles by remember { mutableStateOf<List<com.example.capabilities.pc.PcFileEntry>>(emptyList()) }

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
                .padding(bottom = 24.dp)
                .testTag("swarm_sheet"),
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
                            text = "Enjambre de MURs",
                            style = MaterialTheme.typography.headlineSmall,
                            color = Bone,
                        )
                        Text(
                            text = when {
                                state.running -> "Activo · ${state.discoveryLabel}" +
                                    if (state.listeningPort > 0) " · puerto ${state.listeningPort}" else ""
                                state.enabled -> "Iniciando descubrimiento…"
                                else -> "Apagado"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (state.running) Aqua else Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("close_swarm_button")) {
                    Icon(imageVector = Icons.Filled.Close, contentDescription = "Cerrar", tint = Muted)
                }
            }

            Text(
                text = "Estos pares son otros MURs (no son contactos personales del usuario). Se usan para comunicación " +
                    "cifrada MUR↔MUR (AES-256-GCM) y como intermediarios de búsqueda. Los contactos reales entre " +
                    "usuarios se gestionan aparte en Networking y requieren autorización explícita.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )

            Surface(
                onClick = onOpenNetworking,
                shape = RoundedCornerShape(14.dp),
                color = if (networkingPendingCount > 0) CopperHot.copy(alpha = 0.16f) else Aqua.copy(alpha = 0.10f),
                border = BorderStroke(
                    1.dp,
                    if (networkingPendingCount > 0) CopperHot.copy(alpha = 0.65f) else Aqua.copy(alpha = 0.45f),
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("swarm_open_networking_button"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Groups,
                        contentDescription = null,
                        tint = if (networkingPendingCount > 0) CopperHot else Aqua,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Contactos del usuario · Networking",
                            style = MaterialTheme.typography.labelLarge,
                            color = Bone,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (networkingPendingCount > 0) {
                                "$networkingPendingCount autorización(es) pendiente(s) · Toca para responder"
                            } else {
                                "Agenda humana autorizada (separada de los MURs del Enjambre)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (networkingPendingCount > 0) CopperHot else Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (state.running) Aqua.copy(alpha = 0.12f) else Ink2.copy(alpha = 0.9f),
                border = BorderStroke(1.dp, if (state.running) Aqua.copy(alpha = 0.55f) else Line),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Activar Enjambre",
                                style = MaterialTheme.typography.titleSmall,
                                color = Bone,
                            )
                            Text(
                                text = "WiFi/LAN (mDNS + UDP) · Bluetooth · Remoto cifrado",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = state.enabled,
                            onCheckedChange = onToggleEnabled,
                            modifier = Modifier.testTag("swarm_enabled_switch"),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Descubrimiento y enlace Bluetooth",
                                style = MaterialTheme.typography.titleSmall,
                                color = Bone,
                            )
                            val btDesc = when {
                                state.bluetoothEnabled && state.bluetoothStatus.isNotBlank() -> state.bluetoothStatus
                                state.bluetoothEnabled -> "Pendiente de activar Enjambre"
                                else -> "Conecta MUR cercanos sin WiFi (BLE + L2CAP/RFCOMM)"
                            }
                            Text(
                                text = btDesc,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (state.bluetoothActive) Aqua else Muted,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = state.bluetoothEnabled,
                            onCheckedChange = onToggleBluetooth,
                            modifier = Modifier.testTag("swarm_bluetooth_switch"),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Comunicación a distancia (fuera de LAN)",
                                style = MaterialTheme.typography.titleSmall,
                                color = Bone,
                            )
                            val remDesc = when {
                                state.remoteEnabled && state.remoteStatus.isNotBlank() -> state.remoteStatus
                                state.remoteEnabled -> "En espera de activar Enjambre (${state.remoteProvider.labelEs})"
                                else -> "Elige Firebase (Google Sign-In al habilitar) o MQTT con cifrado E2E"
                            }
                            Text(
                                text = remDesc,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (state.remoteConnected) Aqua else Muted,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = state.remoteEnabled,
                            onCheckedChange = onToggleRemote,
                            modifier = Modifier.testTag("swarm_remote_switch"),
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SwarmRemoteProvider.entries.forEach { provider ->
                            val selected = state.remoteProvider == provider
                            FilterChip(
                                selected = selected,
                                onClick = { onSelectRemoteProvider(provider) },
                                label = { Text(provider.labelEs, fontSize = 12.sp) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = Aqua.copy(alpha = 0.22f),
                                    selectedLabelColor = Aqua,
                                    labelColor = Muted,
                                ),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("swarm_remote_provider_${provider.id}"),
                            )
                        }
                    }

                    if (state.remoteEnabled) {
                        when (state.remoteProvider) {
                            SwarmRemoteProvider.FIREBASE -> {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = StageMid.copy(alpha = 0.55f),
                                    border = BorderStroke(1.dp, Line),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        if (state.remoteAuthSignedIn) {
                                            Text(
                                                text = "Conectado con Google: ${state.remoteAuthLabel}",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = Aqua,
                                            )
                                            Text(
                                                text = "Tus otros dispositivos con la misma cuenta se descubren automáticamente. Para hablar con otra persona, comparte tu tarjeta.",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Muted,
                                            )
                                            OutlinedButton(
                                                onClick = onGoogleSignOut,
                                                modifier = Modifier
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .testTag("swarm_firebase_signout_button"),
                                            ) {
                                                Text("Cerrar sesión de Google", color = Copper, fontSize = 12.sp)
                                            }
                                        } else {
                                            Text(
                                                text = "Firebase Firestore usa tu cuenta de Google para autenticar tu buzón cifrado y encontrar tus dispositivos.",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Muted,
                                            )
                                            Button(
                                                onClick = onGoogleSignIn,
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = Aqua,
                                                    contentColor = AquaInk,
                                                ),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .testTag("swarm_firebase_signin_button"),
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.AccountCircle,
                                                    contentDescription = "Iniciar sesión con Google",
                                                )
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text("Iniciar sesión con Google", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                            }
                                        }
                                    }
                                }
                            }

                            SwarmRemoteProvider.MQTT -> {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = StageMid.copy(alpha = 0.55f),
                                    border = BorderStroke(1.dp, Line),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            OutlinedTextField(
                                                value = mqttHostInput,
                                                onValueChange = { mqttHostInput = it.take(128) },
                                                label = { Text("Broker MQTT") },
                                                singleLine = true,
                                                colors = OutlinedTextFieldDefaults.colors(
                                                    focusedBorderColor = Aqua,
                                                    unfocusedBorderColor = Line,
                                                    focusedTextColor = Bone,
                                                    unfocusedTextColor = Bone,
                                                    focusedLabelColor = Aqua,
                                                    unfocusedLabelColor = Muted,
                                                ),
                                                modifier = Modifier
                                                    .weight(1.7f)
                                                    .testTag("swarm_mqtt_host_input"),
                                            )
                                            OutlinedTextField(
                                                value = mqttPortInput,
                                                onValueChange = { mqttPortInput = it.filter(Char::isDigit).take(5) },
                                                label = { Text("Puerto") },
                                                singleLine = true,
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                                colors = OutlinedTextFieldDefaults.colors(
                                                    focusedBorderColor = Aqua,
                                                    unfocusedBorderColor = Line,
                                                    focusedTextColor = Bone,
                                                    unfocusedTextColor = Bone,
                                                    focusedLabelColor = Aqua,
                                                    unfocusedLabelColor = Muted,
                                                ),
                                                modifier = Modifier
                                                    .weight(0.9f)
                                                    .testTag("swarm_mqtt_port_input"),
                                            )
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            OutlinedTextField(
                                                value = mqttUserInput,
                                                onValueChange = { mqttUserInput = it.take(64) },
                                                label = { Text("Usuario (opc.)") },
                                                singleLine = true,
                                                colors = OutlinedTextFieldDefaults.colors(
                                                    focusedBorderColor = Aqua,
                                                    unfocusedBorderColor = Line,
                                                    focusedTextColor = Bone,
                                                    unfocusedTextColor = Bone,
                                                    focusedLabelColor = Aqua,
                                                    unfocusedLabelColor = Muted,
                                                ),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .testTag("swarm_mqtt_user_input"),
                                            )
                                            OutlinedTextField(
                                                value = mqttPassInput,
                                                onValueChange = { mqttPassInput = it.take(64) },
                                                label = { Text("Clave (opc.)") },
                                                singleLine = true,
                                                visualTransformation = PasswordVisualTransformation(),
                                                colors = OutlinedTextFieldDefaults.colors(
                                                    focusedBorderColor = Aqua,
                                                    unfocusedBorderColor = Line,
                                                    focusedTextColor = Bone,
                                                    unfocusedTextColor = Bone,
                                                    focusedLabelColor = Aqua,
                                                    unfocusedLabelColor = Muted,
                                                ),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .testTag("swarm_mqtt_pass_input"),
                                            )
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            OutlinedTextField(
                                                value = mqttPrefixInput,
                                                onValueChange = { mqttPrefixInput = it.take(64) },
                                                label = { Text("Prefijo tópico") },
                                                singleLine = true,
                                                colors = OutlinedTextFieldDefaults.colors(
                                                    focusedBorderColor = Aqua,
                                                    unfocusedBorderColor = Line,
                                                    focusedTextColor = Bone,
                                                    unfocusedTextColor = Bone,
                                                    focusedLabelColor = Aqua,
                                                    unfocusedLabelColor = Muted,
                                                ),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .testTag("swarm_mqtt_prefix_input"),
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                Text("TLS", style = MaterialTheme.typography.labelSmall, color = Muted)
                                                Switch(
                                                    checked = mqttTlsInput,
                                                    onCheckedChange = {
                                                        mqttTlsInput = it
                                                        if (it && mqttPortInput == "1883") mqttPortInput = "8883"
                                                        if (!it && mqttPortInput == "8883") mqttPortInput = "1883"
                                                    },
                                                    modifier = Modifier.testTag("swarm_mqtt_tls_switch"),
                                                )
                                            }
                                        }
                                        Button(
                                            onClick = {
                                                onSaveMqttConfig(
                                                    mqttHostInput,
                                                    mqttPortInput,
                                                    mqttTlsInput,
                                                    mqttUserInput,
                                                    mqttPassInput,
                                                    mqttPrefixInput,
                                                )
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = Aqua,
                                                contentColor = AquaInk,
                                            ),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .defaultMinSize(minHeight = 48.dp)
                                                .testTag("swarm_mqtt_save_button"),
                                        ) {
                                            Text("Guardar y conectar MQTT", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                            }

                            SwarmRemoteProvider.HTTPS_RELAY -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    OutlinedTextField(
                                        value = relayUrlInput,
                                        onValueChange = { relayUrlInput = it.take(180) },
                                        label = { Text("Servidor relay HTTPS") },
                                        singleLine = true,
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = Aqua,
                                            unfocusedBorderColor = Line,
                                            focusedTextColor = Bone,
                                            unfocusedTextColor = Bone,
                                            focusedLabelColor = Aqua,
                                            unfocusedLabelColor = Muted,
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("swarm_relay_url_input"),
                                    )
                                    OutlinedButton(
                                        onClick = { onSaveRelayUrl(relayUrlInput) },
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .testTag("swarm_relay_save_button"),
                                    ) {
                                        Text("Usar", fontSize = 12.sp)
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedButton(
                                onClick = {
                                    val card = onExportInviteCard()
                                    if (card.isNotBlank()) {
                                        clipboard.setText(AnnotatedString(card))
                                        cardCopiedHint = true
                                    }
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("swarm_export_card_button"),
                            ) {
                                Text(if (cardCopiedHint) "Tarjeta copiada" else "Copiar mi tarjeta", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = {
                                    val card = onExportInviteCard()
                                    if (card.isNotBlank()) {
                                        val share = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_TEXT, card)
                                        }
                                        runCatching {
                                            context.startActivity(Intent.createChooser(share, "Compartir tarjeta MUR"))
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("swarm_share_card_button"),
                            ) {
                                Text("Compartir", fontSize = 12.sp)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = importCardInput,
                                onValueChange = { importCardInput = it.take(1500) },
                                label = { Text("Pegar tarjeta mur-card://v1/…") },
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = Aqua,
                                    unfocusedBorderColor = Line,
                                    focusedTextColor = Bone,
                                    unfocusedTextColor = Bone,
                                    focusedLabelColor = Aqua,
                                    unfocusedLabelColor = Muted,
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("swarm_import_card_input"),
                            )
                            OutlinedButton(
                                onClick = {
                                    if (importCardInput.isNotBlank()) {
                                        onImportInviteCard(importCardInput)
                                        importCardInput = ""
                                    }
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("swarm_import_card_button"),
                            ) {
                                Text("Agregar", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            // --- Conversación autónoma (Fase 2) ---
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = StageMid.copy(alpha = 0.55f),
                border = BorderStroke(1.dp, Line),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Conversación autónoma entre MUR",
                                style = MaterialTheme.typography.titleSmall,
                                color = Bone,
                            )
                            Text(
                                text = "Si dos MUR aprobados se conectan, charlan solos (debate, estudio, análisis o trabajo) con tope de intervenciones y pausa automática. Tu voz siempre tiene prioridad.",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = state.dialogue.autoEnabled,
                            onCheckedChange = onToggleDialogue,
                            modifier = Modifier.testTag("swarm_dialogue_switch"),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Leer en voz alta los mensajes del otro MUR",
                                style = MaterialTheme.typography.titleSmall,
                                color = Bone,
                            )
                            Text(
                                text = "Cada MUR ya pronuncia lo que envía. Actívalo solo si los móviles no están en la misma sala (evita eco).",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = readPeerAloud,
                            onCheckedChange = onToggleReadPeerAloud,
                            modifier = Modifier.testTag("swarm_read_aloud_switch"),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Mantener conversación en segundo plano",
                                style = MaterialTheme.typography.titleSmall,
                                color = Bone,
                            )
                            Text(
                                text = "Si se activa, la charla entre MUR sigue aunque uses el móvil (solo se detiene si lo pides).",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = swarmBackgroundContinue,
                            onCheckedChange = onToggleBackgroundContinue,
                            modifier = Modifier.testTag("swarm_background_continue_switch"),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Modo silencioso del Enjambre",
                                style = MaterialTheme.typography.titleSmall,
                                color = Bone,
                            )
                            Text(
                                text = "Silencia solo la viva voz entre MUR (sigue en segundo plano y en silencio). Tus respuestas siguen con voz.",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = voiceSilentMode,
                            onCheckedChange = onToggleVoiceSilentMode,
                            modifier = Modifier.testTag("voice_silent_mode_switch"),
                        )
                    }
                    if (state.dialogue.background) {
                        Text(
                            text = "La persona está interactuando con MUR: la conversación entre pares sigue en segundo plano y sin voz.",
                            style = MaterialTheme.typography.labelSmall,
                            color = Aqua,
                        )
                    }
                    if (state.dialogue.threads.isNotEmpty()) {
                        Text(
                            text = "Hilos: ${state.dialogue.threads.size} · activos: ${state.dialogue.activeCount}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                        )
                    }
                }
            }

            // --- Canales MUR-MUR (Fase networking) ---
            if (state.channels.isNotEmpty() || state.enabled) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = StageMid.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, Line),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Canales MUR-MUR",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = Bone,
                                )
                                Text(
                                    text = "Crea canales para conversar con varios MUR. Solo el creador puede eliminar un canal; al salir o eliminar, todos los miembros son notificados.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Muted,
                                )
                            }
                        }
                        var newChannelName by remember { mutableStateOf("") }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = newChannelName,
                                onValueChange = { newChannelName = it.take(32) },
                                label = { Text("Nuevo canal") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                onClick = {
                                    if (newChannelName.isNotBlank()) {
                                        onChannelAction("channel_create", "", newChannelName)
                                        newChannelName = ""
                                    }
                                },
                                modifier = Modifier.testTag("swarm_channel_create"),
                            ) {
                                Text("Crear", fontSize = 12.sp)
                            }
                        }
                        if (state.channels.isNotEmpty()) {
                            Text(
                                text = "Canales activos (${state.channels.size})",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                            state.channels.forEach { ch ->
                                val esCreador = ch.creatorPeerId == state.localPeerId
                                val esMiembro = ch.members.containsKey(state.localPeerId)
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = "${ch.name} · ${ch.members.size} miembro(s)",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = Bone,
                                        )
                                        Text(
                                            text = if (esCreador) "Tú (creador)" else if (esMiembro) "Miembro" else "No eres miembro",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (esCreador) Aqua else Muted,
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (!esMiembro) {
                                            OutlinedButton(
                                                onClick = { onChannelAction("channel_join", ch.channelId, "") },
                                                modifier = Modifier.testTag("swarm_channel_join_${ch.channelId}"),
                                            ) {
                                                Text("Unirse", fontSize = 12.sp)
                                            }
                                        }
                                        if (esMiembro) {
                                            OutlinedButton(
                                                onClick = { onChannelAction("channel_leave", ch.channelId, "") },
                                                modifier = Modifier.testTag("swarm_channel_leave_${ch.channelId}"),
                                            ) {
                                                Text("Salir", fontSize = 12.sp)
                                            }
                                        }
                                        if (esCreador) {
                                            OutlinedButton(
                                                onClick = { onChannelAction("channel_remove", ch.channelId, "") },
                                                modifier = Modifier.testTag("swarm_channel_remove_${ch.channelId}"),
                                            ) {
                                                Text("Eliminar", color = CopperHot, fontSize = 12.sp)
                                            }
                                        }
                                    }
                                    var channelMsg by remember(ch.channelId) { mutableStateOf("") }
                                    var channelMsgOpen by remember(ch.channelId) { mutableStateOf(false) }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        if (esMiembro) {
                                            OutlinedButton(
                                                onClick = { channelMsgOpen = !channelMsgOpen },
                                                modifier = Modifier.testTag("swarm_channel_send_toggle_${ch.channelId}"),
                                            ) {
                                                Text(if (channelMsgOpen) "Cancelar" else "Enviar mensaje", fontSize = 12.sp)
                                            }
                                            if (channelMsgOpen) {
                                                OutlinedTextField(
                                                    value = channelMsg,
                                                    onValueChange = { channelMsg = it.take(4000) },
                                                    label = { Text("Mensaje al canal") },
                                                    singleLine = true,
                                                    modifier = Modifier.weight(1f),
                                                )
                                                OutlinedButton(
                                                    onClick = {
                                                        if (channelMsg.isNotBlank()) {
                                                            onChannelAction("channel_send", ch.channelId, channelMsg)
                                                            channelMsg = ""
                                                            channelMsgOpen = false
                                                        }
                                                    },
                                                    modifier = Modifier.testTag("swarm_channel_send_${ch.channelId}"),
                                                ) {
                                                    Text("Enviar", fontSize = 12.sp)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            Text(
                                text = "Aún no hay canales. Crea uno para conversar con varios MUR cercanos.",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                        }
                    }
                }
            }

            if (state.lastError != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = CopperHot.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, CopperHot.copy(alpha = 0.5f)),
                ) {
                    Text(
                        text = "Aviso de red: ${state.lastError}",
                        style = MaterialTheme.typography.labelMedium,
                        color = Bone,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            if (state.localPeerId.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = StageMid.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, Line),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Yo soy ${state.localName}",
                                style = MaterialTheme.typography.titleSmall,
                                color = Bone,
                            )
                            TextButton(
                                onClick = { editingName = !editingName },
                                modifier = Modifier.testTag("swarm_rename_button"),
                            ) {
                                Text(if (editingName) "Cancelar" else "Cambiar nombre", color = Aqua)
                            }
                        }
                        Text(
                            text = "peer_id ${state.localPeerId}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Huella ${state.localFingerprint}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (editingName) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedTextField(
                                    value = localName,
                                    onValueChange = { localName = it.take(24) },
                                    label = { Text("Nombre público") },
                                    singleLine = true,
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = Aqua,
                                        unfocusedBorderColor = Line,
                                        focusedTextColor = Bone,
                                        unfocusedTextColor = Bone,
                                        focusedLabelColor = Aqua,
                                        unfocusedLabelColor = Muted,
                                    ),
                                    modifier = Modifier.weight(1f),
                                )
                                Button(
                                    onClick = {
                                        onRenameLocal(localName)
                                        editingName = false
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Aqua,
                                        contentColor = com.example.ui.theme.AquaInk,
                                    ),
                                ) {
                                    Text("Guardar")
                                }
                            }
                        }
                    }
                }
            }

            // --- Avisos recientes ---
            if (state.alerts.isNotEmpty()) {
                Text(
                    text = "Avisos",
                    style = MaterialTheme.typography.titleSmall,
                    color = Bone,
                )
                state.alerts.takeLast(3).reversed().forEach { alert ->
                    val tone = when (alert.kind) {
                        com.example.capabilities.swarm.SwarmAlertKind.SECURITY,
                        com.example.capabilities.swarm.SwarmAlertKind.AUTO_BLOCK,
                        -> CopperHot
                        com.example.capabilities.swarm.SwarmAlertKind.WARNING -> Copper
                        com.example.capabilities.swarm.SwarmAlertKind.INFO -> Aqua
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = tone.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, tone.copy(alpha = 0.45f)),
                    ) {
                        Text(
                            text = alert.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = Bone,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
            }

            // --- Pares cercanos ---
            Text(
                text = "MUR cercanos (${state.peers.size} · ${state.onlineCount} en línea · ${state.pendingCount} por aprobar)",
                style = MaterialTheme.typography.titleSmall,
                color = Bone,
            )
            if (state.peers.isEmpty()) {
                Text(
                    text = when {
                        !state.running -> "Activa el Enjambre para descubrir otros MUR por WiFi, Bluetooth o enlace remoto."
                        state.remoteEnabled && state.remoteProvider == SwarmRemoteProvider.FIREBASE && !state.remoteAuthSignedIn ->
                            "Inicia sesión con Google en el enlace Firebase para descubrir tus dispositivos o importar una tarjeta mur-card://."
                        state.remoteEnabled ->
                            "Buscando MUR por red local y ${state.remoteProvider.labelEs}… Si está en otra red, asegúrate de que ambos tengan el enlace remoto activo o importa su tarjeta mur-card://."
                        else ->
                            "Buscando MUR en la red local… Asegúrate de que el otro MUR tenga Enjambre activo en la misma WiFi o activa el enlace remoto."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
            }
            state.peers.forEach { peer ->
                key(peer.peerId) {
                    SwarmPeerCard(
                        peer = peer,
                    sendOpen = sendToPeerId == peer.peerId,
                    sendText = sendText,
                    dialogueThread = state.dialogue.threads.firstOrNull {
                        it.peerId.equals(peer.peerId, ignoreCase = true)
                    },
                    onApprove = { onApprove(peer.peerId) },
                    onRevoke = { onRevoke(peer.peerId) },
                    onForget = { onForget(peer.peerId) },
                    onBlock = { category, reason -> onBlock(peer.peerId, category, reason) },
                    onUnblock = { onUnblock(peer.peerId) },
                    onPing = { onPing(peer.peerId) },
                    onDialogueAction = { action -> onDialogueAction(peer.peerId, action) },
                    onShareProfile = { onShareProfile(peer.peerId) },
                    onOpenFilePicker = {
                        shareableFiles = onListShareableFiles()
                        fileNoteInput = ""
                        filePickerPeer = peer
                    },
                    onToggleSend = {
                        if (sendToPeerId == peer.peerId) {
                            sendToPeerId = null
                        } else {
                            sendToPeerId = peer.peerId
                            sendText = ""
                        }
                    },
                    onSendTextChange = { sendText = it.take(4000) },
                        onSend = {
                            if (sendText.isNotBlank()) {
                                onSend(peer.peerId, sendText)
                                sendText = ""
                                sendToPeerId = null
                            }
                        },
                    )
                }
            }

            // --- Bloqueados ---
            if (state.blocks.isNotEmpty()) {
                Text(
                    text = "Bloqueados localmente (${state.blocks.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = CopperHot,
                )
                state.blocks.forEach { block ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = CopperHot.copy(alpha = 0.10f),
                        border = BorderStroke(1.dp, CopperHot.copy(alpha = 0.4f)),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            val rec = state.peers.firstOrNull { it.peerId == block.peerId }
                            Text(
                                text = "${rec?.displayName ?: "MUR-${block.peerId.take(6)}"} · ${block.category.labelEs}" +
                                    if (block.autoBlocked) " · automático" else " · manual",
                                style = MaterialTheme.typography.labelLarge,
                                color = Bone,
                            )
                            if (block.reason.isNotBlank()) {
                                Text(
                                    text = block.reason,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Muted,
                                )
                            }
                            if (block.quarantineCount > 0) {
                                Text(
                                    text = "${block.quarantineCount} mensaje(s) en cuarentena local (no llegaron al prompt)" +
                                        block.quarantinePreviews.lastOrNull()?.let { " · «${it.take(120)}»" }.orEmpty(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Muted,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { onUnblock(block.peerId) },
                                    modifier = Modifier.testTag("swarm_unblock_${block.peerId}"),
                                ) {
                                    Text("Desbloquear", color = Aqua)
                                }
                            }
                        }
                    }
                }
            }

            // --- Bandeja local con filtros por categoría ---
            if (state.inbox.isNotEmpty()) {
                var selectedInboxCategory by remember { mutableStateOf(SwarmInboxCategory.ALL) }
                val categoryCounts = remember(state.inbox) {
                    val counts = mutableMapOf<SwarmInboxCategory, Int>()
                    counts[SwarmInboxCategory.ALL] = state.inbox.size
                    state.inbox.forEach { msg ->
                        val cat = msg.inboxCategory()
                        counts[cat] = (counts[cat] ?: 0) + 1
                    }
                    counts
                }
                val filteredInbox = remember(state.inbox, selectedInboxCategory) {
                    val base = if (selectedInboxCategory == SwarmInboxCategory.ALL) {
                        state.inbox
                    } else {
                        state.inbox.filter { it.inboxCategory() == selectedInboxCategory }
                    }
                    base.takeLast(20).reversed()
                }
                Text(
                    text = "Bandeja del Enjambre (${state.inbox.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = Bone,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SwarmInboxCategory.entries.forEach { cat ->
                        val count = categoryCounts[cat] ?: 0
                        val selected = selectedInboxCategory == cat
                        FilterChip(
                            selected = selected,
                            onClick = { selectedInboxCategory = cat },
                            label = {
                                Text(
                                    text = if (count > 0 && cat != SwarmInboxCategory.ALL) "${cat.labelEs} ($count)" else if (cat == SwarmInboxCategory.ALL) "${cat.labelEs} ($count)" else cat.labelEs,
                                    maxLines = 1,
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = StageMid,
                                labelColor = Muted,
                                selectedContainerColor = Aqua.copy(alpha = 0.22f),
                                selectedLabelColor = Aqua,
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = Line,
                                selectedBorderColor = Aqua.copy(alpha = 0.7f),
                            ),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("swarm_inbox_filter_${cat.name.lowercase()}"),
                        )
                    }
                }
                if (filteredInbox.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = StageMid.copy(alpha = 0.4f),
                        border = BorderStroke(1.dp, Line),
                    ) {
                        Text(
                            text = "No hay eventos en «${selectedInboxCategory.labelEs}» todavía.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                        )
                    }
                } else {
                    filteredInbox.forEach { msg ->
                        val msgCat = msg.inboxCategory()
                        val badgeColor = when {
                            msg.safetyLabel.startsWith("Aviso") -> CopperHot
                            msgCat == SwarmInboxCategory.FILES -> Aqua
                            msgCat == SwarmInboxCategory.BOARD -> Aqua
                            msgCat == SwarmInboxCategory.NETWORKING -> CopperHot
                            msg.safetyLabel == "OK" -> Aqua
                            else -> Copper
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = StageMid.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, Line),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "${msg.peerName} · ${msg.safetyLabel}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = badgeColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    val receivedLabel = com.example.capabilities.swarm.SwarmHub.formatReceivedTime(msg.receivedAtMs)
                                    if (receivedLabel.isNotEmpty()) {
                                        Text(
                                            text = receivedLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Muted,
                                            maxLines = 1,
                                            modifier = Modifier.testTag("swarm_inbox_time_${msg.id}"),
                                        )
                                    }
                                }
                                Text(
                                    text = msg.text,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Bone,
                                    maxLines = 6,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            Text(
                text = "Privacidad: solo se comparte tu tarjeta pública. Los archivos colaborativos " +
                    "entre MUR salen únicamente del PC de MUR (workspace/, máx. 1 MB; sin ejecutables " +
                    "ni secretos) y se guardan en workspace/swarm_inbox/ sin ejecutarse.",
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
            )
        }
    }

    val targetPeer = filePickerPeer
    if (targetPeer != null) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { filePickerPeer = null },
            containerColor = Ink2,
            titleContentColor = Bone,
            textContentColor = Bone,
            title = {
                Text(
                    text = "Enviar archivo de workspace/ a ${targetPeer.displayName}",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Solo se muestran archivos seguros dentro del PC de MUR (máx. 1 MB). " +
                            "El receptor lo guarda en workspace/swarm_inbox/ sin ejecutarlo.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                    OutlinedTextField(
                        value = fileNoteInput,
                        onValueChange = { fileNoteInput = it.take(200) },
                        label = { Text("Nota opcional", fontSize = 12.sp) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Aqua,
                            unfocusedBorderColor = Line,
                            focusedTextColor = Bone,
                            unfocusedTextColor = Bone,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("swarm_file_note_input"),
                    )
                    if (shareableFiles.isEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = StageMid.copy(alpha = 0.5f),
                            border = BorderStroke(1.dp, Line),
                        ) {
                            Text(
                                text = "No hay archivos compartibles en workspace/ todavía. " +
                                    "Crea o guarda documentos/código (.txt, .md, .html, .js, .py, .docx, .pdf…) en el PC de MUR.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Muted,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    } else {
                        shareableFiles.take(30).forEach { entry ->
                            Surface(
                                onClick = {
                                    onSendFile(targetPeer.peerId, entry.relativePath, fileNoteInput)
                                    filePickerPeer = null
                                },
                                shape = RoundedCornerShape(10.dp),
                                color = StageMid.copy(alpha = 0.6f),
                                border = BorderStroke(1.dp, Line),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("swarm_pick_file_${entry.name}"),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = entry.relativePath,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Bone,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = com.example.capabilities.swarm.SwarmFileTransfer.formatBytes(entry.size),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Aqua,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { shareableFiles = onListShareableFiles() },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text("Actualizar", color = Aqua)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { filePickerPeer = null },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                ) {
                    Text("Cerrar", color = Muted)
                }
            },
        )
    }
}

@Composable
private fun SwarmPeerCard(
    peer: SwarmPeerView,
    sendOpen: Boolean,
    sendText: String,
    dialogueThread: com.example.capabilities.swarm.SwarmDialogueThread?,
    onApprove: () -> Unit,
    onRevoke: () -> Unit,
    onForget: () -> Unit,
    onBlock: (String, String) -> Unit,
    onUnblock: () -> Unit,
    onPing: () -> Unit,
    onDialogueAction: (String) -> Unit,
    onShareProfile: (() -> Unit)? = null,
    onOpenFilePicker: (() -> Unit)? = null,
    onToggleSend: () -> Unit,
    onSendTextChange: (String) -> Unit,
    onSend: () -> Unit,
) {
    var blockOpen by remember { mutableStateOf(false) }
    var blockCategory by remember { mutableStateOf("other") }
    var blockReason by remember { mutableStateOf("") }
    val pending = peer.status == SwarmPeerStatus.PENDING && !peer.blocked
    val accent = when {
        peer.blocked -> CopperHot
        pending -> Copper
        peer.online -> Aqua
        else -> Muted
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (peer.online && !peer.blocked) accent.copy(alpha = 0.10f) else Ink2.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, accent.copy(alpha = if (peer.online || pending) 0.55f else 0.3f)),
        modifier = Modifier.testTag("swarm_peer_${peer.peerId}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = peer.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        color = Bone,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val connectionText = if (peer.online) {
                        val via = peer.transportLabel?.let { " · $it" }.orEmpty()
                        "conexión cifrada$via"
                    } else {
                        "sin conexión"
                    }
                    Text(
                        text = "Huella " + peer.fingerprintShort + "… · " + connectionText,
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val proxText = when (peer.proximity) {
                        com.example.capabilities.swarm.SwarmProximity.NEAR -> "Cerca (<1 m)"
                        com.example.capabilities.swarm.SwarmProximity.FAR -> "Lejana (>1 m)"
                        com.example.capabilities.swarm.SwarmProximity.UNKNOWN -> "Proximidad desconocida"
                        else -> "Desconocida"
                    }
                    Text(
                        text = proxText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (peer.proximity == com.example.capabilities.swarm.SwarmProximity.NEAR) Aqua else Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = accent.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.5f)),
                ) {
                    Text(
                        text = peer.statusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = accent,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            if (peer.sas != null && !peer.blocked) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Ink2.copy(alpha = 0.8f),
                    border = BorderStroke(1.dp, Line),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Text(
                            text = "Código de verificación: ${formatSas(peer.sas)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (pending) Copper else Aqua,
                            fontWeight = FontWeight.Bold,
                        )
                        if (pending) {
                            Text(
                                text = "Debe coincidir en ambos MUR antes de aprobar.",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                        }
                    }
                }
            }

            if (peer.blocked) {
                Text(
                    text = "Bloqueado (${peer.block?.category?.labelEs ?: "otro"}). Sus mensajes se descartan antes del prompt.",
                    style = MaterialTheme.typography.labelSmall,
                    color = CopperHot,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onUnblock) { Text("Desbloquear", color = Aqua) }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (pending || peer.status == SwarmPeerStatus.REVOKED) {
                        Button(
                            onClick = onApprove,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Aqua,
                                contentColor = com.example.ui.theme.AquaInk,
                            ),
                            modifier = Modifier.testTag("swarm_approve_${peer.peerId}"),
                        ) {
                            Text("Aprobar", fontSize = 12.sp)
                        }
                    }
                    if (peer.status == SwarmPeerStatus.APPROVED) {
                        OutlinedButton(onClick = onPing, modifier = Modifier.testTag("swarm_ping_${peer.peerId}")) {
                            Text("Ping", fontSize = 12.sp)
                        }
                        if (onShareProfile != null) {
                            OutlinedButton(
                                onClick = onShareProfile!!,
                                modifier = Modifier.testTag("swarm_share_profile_${peer.peerId}"),
                            ) {
                                Text("Compartir perfil", fontSize = 12.sp)
                            }
                        }
                        OutlinedButton(onClick = onToggleSend, modifier = Modifier.testTag("swarm_send_${peer.peerId}")) {
                            Text(if (sendOpen) "Cerrar" else "Mensaje", fontSize = 12.sp)
                        }
                        if (onOpenFilePicker != null) {
                            OutlinedButton(
                                onClick = onOpenFilePicker,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("swarm_send_file_${peer.peerId}"),
                            ) {
                                Text("Archivo", fontSize = 12.sp)
                            }
                        }
                        OutlinedButton(onClick = onRevoke, modifier = Modifier.testTag("swarm_revoke_${peer.peerId}")) {
                            Text("Revocar", color = Copper, fontSize = 12.sp)
                        }
                    }
                    if (peer.status == SwarmPeerStatus.PENDING) {
                        OutlinedButton(onClick = onRevoke) {
                            Text("Rechazar", color = Copper, fontSize = 12.sp)
                        }
                    }
                    if (peer.status == SwarmPeerStatus.REVOKED) {
                        OutlinedButton(onClick = onForget) {
                            Text("Olvidar", fontSize = 12.sp)
                        }
                    }
                }
                if (peer.status == SwarmPeerStatus.APPROVED) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("swarm_dialogue_status_${peer.peerId}"),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val thread = dialogueThread
                        if (thread != null) {
                            Text(
                                text = "Conversación: ${thread.statusLabel}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (thread.active) Aqua else Muted,
                            )
                            if (thread.reason.isNotBlank()) {
                                Text(
                                    text = thread.reason,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Muted,
                                )
                            }
                        } else {
                            Text(
                                text = "Conversación: sin iniciar",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (thread == null || thread.paused) {
                                OutlinedButton(
                                    onClick = { onDialogueAction(if (thread == null) "start" else "resume") },
                                    modifier = Modifier.testTag("swarm_dialogue_start_${peer.peerId}"),
                                ) {
                                    Text(if (thread == null) "Iniciar charla" else "Reanudar", fontSize = 12.sp)
                                }
                            }
                            if (thread?.active == true) {
                                OutlinedButton(
                                    onClick = { onDialogueAction("pause") },
                                    modifier = Modifier.testTag("swarm_dialogue_pause_${peer.peerId}"),
                                ) {
                                    Text("Pausar charla", fontSize = 12.sp)
                                }
                            }
                            if (thread != null) {
                                OutlinedButton(
                                    onClick = { onDialogueAction("end") },
                                    modifier = Modifier.testTag("swarm_dialogue_end_${peer.peerId}"),
                                ) {
                                    Text("Detener", color = Copper, fontSize = 12.sp)
                                }
                            }
                        }
                        // Perfil de networking del par (datos no sensibles).
                        peer.profile?.let { profile ->
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "Perfil de networking de ${profile.publicName}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Bone,
                                )
                                if (profile.interests.isNotEmpty()) {
                                    Text(
                                        text = "Intereses: ${profile.interests.joinToString(", ")}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Muted,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (profile.capabilities.isNotEmpty()) {
                                    Text(
                                        text = "Capacidades: ${profile.capabilities.joinToString(", ")}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Muted,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (profile.email.isNotBlank()) {
                                    Text(
                                        text = "Correo: ${profile.email}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Muted,
                                    )
                                }
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = { blockOpen = !blockOpen },
                        modifier = Modifier.testTag("swarm_block_${peer.peerId}"),
                    ) {
                        Text(if (blockOpen) "Cancelar bloqueo" else "Bloquear", color = CopperHot)
                    }
                }
                if (blockOpen) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "¿Por qué bloqueas a ${peer.displayName}? (privado, no se difunde)",
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf("offensive", "dangerous", "spam", "deceptive", "prompt_injection", "other").forEach { cat ->
                                val selected = blockCategory == cat
                                val label = com.example.capabilities.swarm.SwarmBlockCategory.fromId(cat).labelEs
                                if (selected) {
                                    Button(
                                        onClick = { blockCategory = cat },
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = CopperHot,
                                            contentColor = Bone,
                                        ),
                                        modifier = Modifier.testTag("swarm_block_cat_${cat}"),
                                    ) {
                                        Text(label, fontSize = 11.sp)
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = { blockCategory = cat },
                                        modifier = Modifier.testTag("swarm_block_cat_${cat}"),
                                    ) {
                                        Text(label, fontSize = 11.sp, color = Bone)
                                    }
                                }
                            }
                        }
                        OutlinedTextField(
                            value = blockReason,
                            onValueChange = { blockReason = it.take(200) },
                            label = { Text("Motivo breve (opcional)") },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = CopperHot,
                                unfocusedBorderColor = Line,
                                focusedTextColor = Bone,
                                unfocusedTextColor = Bone,
                                focusedLabelColor = CopperHot,
                                unfocusedLabelColor = Muted,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("swarm_block_reason_${peer.peerId}"),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                onClick = {
                                    onBlock(blockCategory, blockReason)
                                    blockReason = ""
                                    blockOpen = false
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = CopperHot,
                                    contentColor = Bone,
                                ),
                                modifier = Modifier.testTag("swarm_block_confirm_${peer.peerId}"),
                            ) {
                                Text("Confirmar bloqueo")
                            }
                        }
                    }
                }
                if (sendOpen) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = sendText,
                            onValueChange = onSendTextChange,
                            label = { Text("Mensaje cifrado para $peer.displayName") },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Aqua,
                                unfocusedBorderColor = Line,
                                focusedTextColor = Bone,
                                unfocusedTextColor = Bone,
                                focusedLabelColor = Aqua,
                                unfocusedLabelColor = Muted,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("swarm_message_input_${peer.peerId}"),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            Button(
                                onClick = onSend,
                                enabled = sendText.isNotBlank(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = Aqua,
                                    contentColor = com.example.ui.theme.AquaInk,
                                ),
                                modifier = Modifier.testTag("swarm_send_confirm_${peer.peerId}"),
                            ) {
                                Text("Enviar")
                            }
                        }
                    }
                }
            }
        }
    }
}
