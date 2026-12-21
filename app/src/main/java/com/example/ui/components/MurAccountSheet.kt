package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.capabilities.config.MurCapabilitiesConfig
import com.example.capabilities.config.MurConfigStore
import com.example.capabilities.identity.GoogleAccount
import com.example.capabilities.identity.IdentityJson
import com.example.capabilities.identity.MurIdentity
import com.example.capabilities.identity.MurIdentityLogic
import com.example.ui.theme.Aqua
import com.example.ui.theme.Bone
import com.example.ui.theme.Copper
import com.example.ui.theme.CopperHot
import com.example.ui.theme.Ink2
import com.example.ui.theme.Line
import com.example.ui.theme.Muted
import com.example.ui.theme.StageMid
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * La ficha personal y la cuenta de Google de MUR (Fase identidad): lo que ella
 * designa una vez sobre sí misma y sus credenciales de correo. Vive solo en el
 * disco privado de la app; la contraseña nunca pasa por el chat ni por el modelo.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MurAccountSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
) {
    if (!visible) return

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val configStore = remember { MurConfigStore(context) }

    var name by remember { mutableStateOf("MUR") }
    var birthDate by remember { mutableStateOf("2004-12-19") }
    var personalData by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        val cfg = runCatching { configStore.current() }.getOrDefault(MurCapabilitiesConfig())
        val identity = IdentityJson.decodeMurIdentity(cfg.murIdentity)
        name = identity.name
        birthDate = identity.birthDate
        personalData = identity.personalData
        val account = IdentityJson.decodeGoogleAccount(cfg.googleAccount)
        email = account.email
        password = account.password
    }

    val agePreview = MurIdentityLogic.ageYears(birthDate, LocalDate.now())
    val accountConfigured = email.isNotBlank() && password.isNotBlank()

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
                    Icon(imageVector = Icons.Filled.AccountCircle, contentDescription = null, tint = Aqua)
                    Column {
                        Text("MUR · su ficha y su cuenta", style = MaterialTheme.typography.headlineSmall, color = Bone)
                        Text(
                            text = if (accountConfigured) "Identidad y cuenta de Google listas" else "Completa su identidad y su correo",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (accountConfigured) Aqua else Muted,
                        )
                    }
                }
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("close_account_button")) {
                    Icon(imageVector = Icons.Filled.Close, contentDescription = "Cerrar", tint = Muted)
                }
            }

            // --- Ficha de identidad ---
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
                    Text("Su ficha personal", style = MaterialTheme.typography.titleSmall, color = Bone)
                    Text(
                        text = "Lo que MUR designa una vez sobre sí misma. Su edad se calcula sola desde la fecha actual —envejece con el tiempo—.",
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted,
                    )
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Nombre") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("identity_name_field"),
                        colors = accountFieldColors(),
                    )
                    OutlinedTextField(
                        value = birthDate,
                        onValueChange = { birthDate = it },
                        label = { Text("Nacimiento (aaaa-mm-dd)") },
                        singleLine = true,
                        supportingText = {
                            Text(
                                text = if (agePreview != null) "Edad hoy: $agePreview años" else "Fecha no válida",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (agePreview != null) Aqua else CopperHot,
                            )
                        },
                        modifier = Modifier.fillMaxWidth().testTag("identity_birth_field"),
                        colors = accountFieldColors(),
                    )
                    OutlinedTextField(
                        value = personalData,
                        onValueChange = { personalData = it },
                        label = { Text("Datos personales que ella designa") },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp).testTag("identity_data_field"),
                        colors = accountFieldColors(),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                    Button(
                        onClick = {
                            if (MurIdentityLogic.ageYears(birthDate, LocalDate.now()) == null) {
                                message = "Fecha de nacimiento no válida (usa aaaa-mm-dd)."
                                return@Button
                            }
                            scope.launch {
                                runCatching {
                                    configStore.update {
                                        it.copy(
                                            murIdentity = IdentityJson.encodeMurIdentity(
                                                MurIdentity(
                                                    name = name.trim().ifBlank { "MUR" }.take(40),
                                                    birthDate = birthDate.trim(),
                                                    personalData = personalData.trim().take(4000),
                                                ),
                                            ),
                                        )
                                    }
                                }.onSuccess {
                                    message = "Ficha guardada ✓ (MUR también puede editarla por chat con identity_update)."
                                }.onFailure { err ->
                                    message = "No se pudo guardar la ficha: ${err.message ?: "error desconocido"}."
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = Ink2),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.fillMaxWidth().testTag("identity_save_button"),
                    ) {
                        Text("Guardar ficha")
                    }
                }
            }

            // --- Cuenta de Google ---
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
                    Text("Su cuenta de Google", style = MaterialTheme.typography.titleSmall, color = Bone)
                    Text(
                        text = "Su correo propio: punto de comunicación y verificaciones. MUR entra sola con gmail_login; " +
                            "si Google pide verificación extra, te pasa el control (TU TURNO). Recomendado: 2 pasos activados y contraseña de aplicación.",
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted,
                    )
                    OutlinedTextField(
                        value = email,
                        onValueChange = { email = it },
                        label = { Text("Correo de MUR") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("account_email_field"),
                        colors = accountFieldColors(),
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Contraseña (o contraseña de aplicación)") },
                        singleLine = true,
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        supportingText = {
                            Text(
                                text = if (accountConfigured) "Configurada ✓" else "Sin configurar todavía",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (accountConfigured) Aqua else Muted,
                            )
                        },
                        trailingIcon = {
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Text(if (passwordVisible) "Ocultar" else "Ver", color = Aqua, fontSize = 12.sp)
                            }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("account_password_field"),
                        colors = accountFieldColors(),
                    )
                    Button(
                        onClick = {
                            scope.launch {
                                runCatching {
                                    configStore.update {
                                        it.copy(googleAccount = IdentityJson.encodeGoogleAccount(GoogleAccount(email.trim(), password)))
                                    }
                                }.onSuccess {
                                    message = if (email.isNotBlank() && password.isNotBlank()) {
                                        "Cuenta guardada ✓ — MUR ya puede entrar sola con gmail_login."
                                    } else {
                                        "Cuenta guardada (incompleta)."
                                    }
                                }.onFailure { err ->
                                    message = "No se pudo guardar la cuenta: ${err.message ?: "error desconocido"}."
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Copper, contentColor = Bone),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.fillMaxWidth().testTag("account_save_button"),
                    ) {
                        Text("Guardar cuenta")
                    }
                }
            }

            message?.let { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium,
                    color = Aqua,
                    modifier = Modifier.testTag("account_message"),
                )
            }

            Text(
                text = "Las credenciales viven solo en el disco privado de la app. La contraseña nunca pasa por el chat ni por el modelo.",
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
            )
        }
    }
}

@Composable
private fun accountFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Bone,
    unfocusedTextColor = Bone,
    focusedLabelColor = Aqua,
    unfocusedLabelColor = Muted,
    cursorColor = Aqua,
)