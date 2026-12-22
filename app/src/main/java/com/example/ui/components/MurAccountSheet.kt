package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.BuildConfig
import com.example.R
import com.example.capabilities.config.MurCapabilitiesConfig
import com.example.capabilities.config.MurConfigStore
import com.example.capabilities.identity.GoogleAccount
import com.example.capabilities.identity.IdentityJson
import com.example.capabilities.identity.MurIdentity
import com.example.capabilities.identity.MurIdentityLogic
import com.example.capabilities.updates.DEFAULT_GITHUB_REPO
import com.example.capabilities.updates.GitHubUpdateCheckState
import com.example.ui.theme.Aqua
import com.example.ui.theme.Bone
import com.example.ui.theme.Copper
import com.example.ui.theme.CopperHot
import com.example.ui.theme.Danger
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
    githubUpdateState: GitHubUpdateCheckState = GitHubUpdateCheckState.Idle,
    githubUpdateRepo: String = DEFAULT_GITHUB_REPO,
    autoCheckGithubUpdates: Boolean = true,
    dismissedGithubVersion: String = "",
    onCheckGithubUpdates: (repoOverride: String?) -> Unit = {},
    onSaveGithubConfig: (repo: String, autoCheck: Boolean) -> Unit = { _, _ -> },
    onOpenGithubRelease: (url: String) -> Unit = {},
    onDismissGithubUpdate: (version: String) -> Unit = {},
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
    var repoInput by remember(githubUpdateRepo) { mutableStateOf(githubUpdateRepo) }
    var autoCheckInput by remember(autoCheckGithubUpdates) { mutableStateOf(autoCheckGithubUpdates) }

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
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(imageVector = Icons.Filled.AccountCircle, contentDescription = null, tint = Aqua)
                    Column {
                        Text(
                            text = "MUR · su ficha y su cuenta",
                            style = MaterialTheme.typography.headlineSmall,
                            color = Bone,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (accountConfigured) "Identidad y cuenta de Google listas" else "Completa su identidad y su correo",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (accountConfigured) Aqua else Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("close_account_button")) {
                    Icon(imageVector = Icons.Filled.Close, contentDescription = "Cerrar", tint = Muted)
                }
            }

            // --- Actualizaciones de la app en GitHub ---
            val updateBorderColor = when (githubUpdateState) {
                is GitHubUpdateCheckState.UpdateAvailable -> CopperHot
                is GitHubUpdateCheckState.UpToDate -> Aqua.copy(alpha = 0.7f)
                is GitHubUpdateCheckState.Error -> Danger.copy(alpha = 0.7f)
                else -> Line
            }
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = StageMid,
                border = BorderStroke(1.dp, updateBorderColor),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("github_updates_card"),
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.SystemUpdate,
                                contentDescription = null,
                                tint = if (githubUpdateState is GitHubUpdateCheckState.UpdateAvailable) CopperHot else Aqua,
                            )
                            Column {
                                Text(
                                    text = stringResource(R.string.github_updates_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = Bone,
                                )
                                Text(
                                    text = "Versión instalada: v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Muted,
                                )
                            }
                        }
                    }

                    when (githubUpdateState) {
                        is GitHubUpdateCheckState.Checking -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(vertical = 4.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = Aqua,
                                )
                                Text(
                                    text = "Consultando GitHub Releases (${githubUpdateState.repo})…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Aqua,
                                )
                            }
                        }
                        is GitHubUpdateCheckState.UpdateAvailable -> {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = CopperHot.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, CopperHot.copy(alpha = 0.55f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "Nueva versión disponible: v${githubUpdateState.latestVersion}",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = CopperHot,
                                    )
                                    Text(
                                        text = githubUpdateState.releaseTitle +
                                            if (githubUpdateState.publishedAt.isNotBlank()) " · ${githubUpdateState.publishedAt}" else "",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Bone,
                                    )
                                    if (githubUpdateState.releaseNotes.isNotBlank()) {
                                        Text(
                                            text = githubUpdateState.releaseNotes,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Muted,
                                            maxLines = 4,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    val primaryUrl = githubUpdateState.apkDownloadUrl ?: githubUpdateState.releaseUrl
                                    Button(
                                        onClick = { onOpenGithubRelease(primaryUrl) },
                                        colors = ButtonDefaults.buttonColors(containerColor = CopperHot, contentColor = Ink2),
                                        shape = RoundedCornerShape(999.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("open_github_release_button"),
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = if (githubUpdateState.apkDownloadUrl != null) {
                                                "Descargar APK en GitHub"
                                            } else {
                                                stringResource(R.string.github_updates_open_btn)
                                            },
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        if (githubUpdateState.apkDownloadUrl != null) {
                                            OutlinedButton(
                                                onClick = { onOpenGithubRelease(githubUpdateState.releaseUrl) },
                                                shape = RoundedCornerShape(999.dp),
                                                border = BorderStroke(1.dp, Line),
                                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Bone),
                                                contentPadding = PaddingValues(horizontal = 12.dp),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .heightIn(min = 48.dp)
                                                    .testTag("open_github_page_button"),
                                            ) {
                                                Text("Ver notas", fontSize = 12.sp)
                                            }
                                        }
                                        if (dismissedGithubVersion != githubUpdateState.latestVersion) {
                                            OutlinedButton(
                                                onClick = { onDismissGithubUpdate(githubUpdateState.latestVersion) },
                                                shape = RoundedCornerShape(999.dp),
                                                border = BorderStroke(1.dp, Line),
                                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Muted),
                                                contentPadding = PaddingValues(horizontal = 12.dp),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .heightIn(min = 48.dp)
                                                    .testTag("dismiss_github_update_button"),
                                            ) {
                                                Text("Ocultar aviso", fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        is GitHubUpdateCheckState.UpToDate -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = Aqua, modifier = Modifier.size(16.dp))
                                Text(
                                    text = "MUR está al día (última en GitHub: v${githubUpdateState.latestVersion})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Aqua,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            OutlinedButton(
                                onClick = { onOpenGithubRelease(githubUpdateState.releaseUrl) },
                                shape = RoundedCornerShape(999.dp),
                                border = BorderStroke(1.dp, Line),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Bone),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("open_github_uptodate_button"),
                            ) {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Abrir repositorio en GitHub", fontSize = 12.sp)
                            }
                        }
                        is GitHubUpdateCheckState.Error -> {
                            Text(
                                text = githubUpdateState.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = Danger,
                            )
                        }
                        GitHubUpdateCheckState.Idle -> {
                            Text(
                                text = "Comprueba en GitHub Releases si existe una versión más reciente que v${BuildConfig.VERSION_NAME}.",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                        }
                    }

                    OutlinedTextField(
                        value = repoInput,
                        onValueChange = { repoInput = it },
                        label = { Text("Repositorio GitHub (usuario/repo o URL)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("github_repo_field"),
                        colors = accountFieldColors(),
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Comprobar automáticamente cada 24 h",
                            style = MaterialTheme.typography.labelMedium,
                            color = Bone,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = autoCheckInput,
                            onCheckedChange = { checked ->
                                autoCheckInput = checked
                                onSaveGithubConfig(repoInput, checked)
                            },
                            colors = SwitchDefaults.colors(checkedThumbColor = Ink2, checkedTrackColor = Aqua),
                            modifier = Modifier.testTag("github_auto_check_switch"),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onSaveGithubConfig(repoInput, autoCheckInput) },
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, Line),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Bone),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("save_github_repo_button"),
                        ) {
                            Text("Guardar", fontSize = 12.sp)
                        }
                        Button(
                            onClick = {
                                onSaveGithubConfig(repoInput, autoCheckInput)
                                onCheckGithubUpdates(repoInput)
                            },
                            enabled = githubUpdateState !is GitHubUpdateCheckState.Checking,
                            colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = Ink2),
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("check_github_update_button"),
                        ) {
                            Text(
                                text = if (githubUpdateState is GitHubUpdateCheckState.Checking) {
                                    "Comprobando…"
                                } else {
                                    stringResource(R.string.github_updates_check_btn)
                                },
                            )
                        }
                    }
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