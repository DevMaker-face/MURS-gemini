package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.domain.NotificationBridgeSettings
import com.example.domain.NotificationRulePolicy
import com.example.domain.NotificationSenderRule
import com.example.notifications.BridgedNotification
import com.example.notifications.SuggestedNotificationAction
import com.example.ui.theme.Aqua
import com.example.ui.theme.AquaInk
import com.example.ui.theme.Bone
import com.example.ui.theme.Copper
import com.example.ui.theme.CopperHot
import com.example.ui.theme.CopperInk
import com.example.ui.theme.Ink
import com.example.ui.theme.Ink2
import com.example.ui.theme.Line
import com.example.ui.theme.Muted
import com.example.ui.theme.StageMid
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationBridgeSheet(
    visible: Boolean,
    accessEnabled: Boolean,
    settings: NotificationBridgeSettings,
    notifications: List<BridgedNotification>,
    notificationRules: List<NotificationSenderRule> = emptyList(),
    onOpenSettings: () -> Unit,
    onToggleAutoRead: (Boolean) -> Unit,
    onToggleWhatsAppOnly: (Boolean) -> Unit,
    onReadAloud: (BridgedNotification) -> Unit,
    onOpenBackground: (BridgedNotification) -> Unit,
    onSendReply: (String, String) -> Unit,
    onTriggerQuickAction: (String, Int) -> Unit,
    onOpenApp: (String) -> Unit,
    onRunSuggestedAction: (BridgedNotification, SuggestedNotificationAction) -> Unit,
    onIgnoreSender: (BridgedNotification) -> Unit = {},
    onDeleteNotificationRule: (String) -> Unit = {},
    onDismissNotification: (BridgedNotification) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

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
                    Icon(
                        imageVector = Icons.Filled.NotificationsActive,
                        contentDescription = null,
                        tint = Aqua,
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.notif_bridge_title),
                            style = MaterialTheme.typography.headlineSmall,
                            color = Bone,
                        )
                        val unreadCount = notifications.count { !it.isReadByMur }
                        Text(
                            text = if (accessEnabled) {
                                "${notifications.size} activas · $unreadCount sin leer por MUR"
                            } else {
                                "Permiso del sistema pendiente"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (accessEnabled) Aqua else CopperHot,
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("close_notif_bridge_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Cerrar",
                        tint = Muted,
                    )
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .testTag("notif_bridge_scroll"),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!accessEnabled) {
                    item(key = "access_banner") {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = StageMid,
                            border = BorderStroke(1.dp, Copper.copy(alpha = 0.6f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("notif_access_banner"),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.notif_access_required_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = CopperHot,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = stringResource(R.string.notif_access_required_body),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Bone,
                                )
                                Button(
                                    onClick = onOpenSettings,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = CopperHot,
                                        contentColor = CopperInk,
                                    ),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("enable_notif_access_button"),
                                ) {
                                    Text(stringResource(R.string.btn_enable_notif_access))
                                }
                            }
                        }
                    }
                }

                // Bridge settings toggles
                item(key = "settings_toggles") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = StageMid,
                        border = BorderStroke(1.dp, Line),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = stringResource(R.string.notif_auto_read_label),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Bone,
                                    modifier = Modifier.weight(1f),
                                )
                                Switch(
                                    checked = settings.autoReadIncoming,
                                    onCheckedChange = onToggleAutoRead,
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = AquaInk,
                                        checkedTrackColor = Aqua,
                                    ),
                                    modifier = Modifier.testTag("notif_auto_read_switch"),
                                )
                            }
                            AnimatedVisibility(visible = settings.autoReadIncoming) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = stringResource(R.string.notif_whatsapp_only_label),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Muted,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Switch(
                                        checked = settings.whatsappPriorityOnly,
                                        onCheckedChange = onToggleWhatsAppOnly,
                                        colors = SwitchDefaults.colors(
                                            checkedThumbColor = CopperInk,
                                            checkedTrackColor = CopperHot,
                                        ),
                                        modifier = Modifier.testTag("notif_whatsapp_only_switch"),
                                    )
                                }
                            }
                        }
                    }
                }

                if (notificationRules.isNotEmpty()) {
                    item(key = "learned_rules") {
                        NotificationRulesStrip(
                            rules = notificationRules,
                            onDeleteRule = onDeleteNotificationRule,
                        )
                    }
                }

                if (notifications.isEmpty()) {
                    item(key = "empty_notifs") {
                        Text(
                            text = stringResource(R.string.notif_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Muted,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                } else {
                    item(key = "notifs_section_header") {
                        Text(
                            text = stringResource(R.string.notif_detected_section_title, notifications.size),
                            style = MaterialTheme.typography.labelMedium,
                            color = Aqua,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .testTag("notif_detected_header"),
                        )
                    }
                    items(notifications, key = { it.id }) { item ->
                        BridgedNotificationCard(
                            item = item,
                            onReadAloud = { onReadAloud(item) },
                            onOpenBackground = { onOpenBackground(item) },
                            onSendReply = { text -> onSendReply(item.id, text) },
                            onTriggerQuickAction = { idx -> onTriggerQuickAction(item.id, idx) },
                            onOpenApp = { onOpenApp(item.id) },
                            onRunSuggestedAction = { sug -> onRunSuggestedAction(item, sug) },
                            onIgnoreSender = { onIgnoreSender(item) },
                            onDismiss = { onDismissNotification(item) },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NotificationRulesStrip(
    rules: List<NotificationSenderRule>,
    onDeleteRule: (String) -> Unit,
) {
    // Colapsado por defecto para que las notificaciones detectadas siempre queden visibles primero.
    var expanded by remember { mutableStateOf(false) }
    val ignoredCount = remember(rules) { rules.count { it.policy == NotificationRulePolicy.IGNORE } }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = StageMid,
        border = BorderStroke(1.dp, Line),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("notif_rules_strip"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("notif_rules_toggle"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = "${stringResource(R.string.notif_rules_title)} (${rules.size})",
                        style = MaterialTheme.typography.labelMedium,
                        color = Bone,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (ignoredCount > 0) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Ink,
                            border = BorderStroke(1.dp, CopperHot.copy(alpha = 0.55f)),
                        ) {
                            Text(
                                text = "$ignoredCount ignor.",
                                style = MaterialTheme.typography.labelSmall,
                                color = CopperHot,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                IconButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.testTag("notif_rules_expand_button"),
                ) {
                    Icon(
                        imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = if (expanded) {
                            stringResource(R.string.notif_rules_collapse_desc)
                        } else {
                            stringResource(R.string.notif_rules_expand_desc)
                        },
                        tint = Muted,
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 152.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                        .testTag("notif_rules_list"),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        rules.sortedByDescending { it.updatedAtMs }.forEach { rule ->
                            val isIgnore = rule.policy == NotificationRulePolicy.IGNORE
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Ink,
                                border = BorderStroke(
                                    1.dp,
                                    when (rule.policy) {
                                        NotificationRulePolicy.IGNORE -> CopperHot.copy(alpha = 0.7f)
                                        NotificationRulePolicy.ALWAYS_READ -> Aqua.copy(alpha = 0.7f)
                                        NotificationRulePolicy.ASK_FIRST -> Line
                                    },
                                ),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(start = 10.dp),
                                ) {
                                    Text(
                                        text = "${rule.target} · ${rule.policy.labelEs}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isIgnore) CopperHot else Aqua,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 180.dp),
                                    )
                                    IconButton(
                                        onClick = { onDeleteRule(rule.id) },
                                        modifier = Modifier.testTag("delete_notif_rule_${rule.id}"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = stringResource(R.string.notif_rule_delete_desc),
                                            tint = Muted,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BridgedNotificationCard(
    item: BridgedNotification,
    onReadAloud: () -> Unit,
    onOpenBackground: () -> Unit,
    onSendReply: (String) -> Unit,
    onTriggerQuickAction: (Int) -> Unit,
    onOpenApp: () -> Unit,
    onRunSuggestedAction: (SuggestedNotificationAction) -> Unit,
    onIgnoreSender: () -> Unit,
    onDismiss: () -> Unit,
) {
    var replyBoxOpen by remember { mutableStateOf(false) }
    var draftReply by remember { mutableStateOf("") }
    val timeLabel = remember(item.timestampMs) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(item.timestampMs))
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = StageMid,
        border = BorderStroke(
            1.dp,
            when {
                item.isWhatsApp && !item.isReadByMur -> Aqua.copy(alpha = 0.75f)
                !item.isReadByMur -> Copper.copy(alpha = 0.6f)
                else -> Line
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("notif_card_${item.id}"),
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (item.isWhatsApp) Aqua.copy(alpha = 0.18f) else Ink,
                        border = BorderStroke(1.dp, if (item.isWhatsApp) Aqua else Line),
                    ) {
                        Text(
                            text = item.appName,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (item.isWhatsApp) Aqua else CopperHot,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                    Text(
                        text = item.displayOrigin,
                        style = MaterialTheme.typography.titleSmall,
                        color = Bone,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = timeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted,
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("dismiss_notif_${item.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.notif_dismiss_desc),
                            tint = Muted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            if (item.declinedByUser) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.NotificationsOff,
                        contentDescription = null,
                        tint = Muted,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.notif_declined_placeholder),
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                }
            } else if (item.isSensitiveOtp) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Security,
                        contentDescription = null,
                        tint = CopperHot,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Código de verificación protegido · ${item.content}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Bone,
                    )
                }
            } else {
                val displayLines = if (item.threadLines.size > 1) {
                    item.threadLines.takeLast(3).joinToString("\n")
                } else {
                    item.content
                }
                Text(
                    text = displayLines,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Bone,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (!item.declinedByUser && item.suggestedActions.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    item.suggestedActions.forEach { sug ->
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Ink,
                            border = BorderStroke(1.dp, Aqua.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clickable { onRunSuggestedAction(sug) },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AutoAwesome,
                                    contentDescription = null,
                                    tint = Aqua,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = sug.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Aqua,
                                )
                            }
                        }
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!item.declinedByUser) {
                    OutlinedButton(
                        onClick = onReadAloud,
                        border = BorderStroke(1.dp, Line),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Bone),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp), tint = CopperHot)
                        Spacer(Modifier.width(5.dp))
                        Text(stringResource(R.string.btn_read_aloud), fontSize = 12.sp)
                    }

                    if (item.canReply) {
                        OutlinedButton(
                            onClick = { replyBoxOpen = !replyBoxOpen },
                            border = BorderStroke(1.dp, Aqua.copy(alpha = 0.6f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Aqua),
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Reply, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Responder", fontSize = 12.sp)
                        }
                    }

                    OutlinedButton(
                        onClick = onOpenBackground,
                        border = BorderStroke(1.dp, Line),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Bone),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Filled.Layers, contentDescription = null, modifier = Modifier.size(16.dp), tint = Aqua)
                        Spacer(Modifier.width(5.dp))
                        Text(stringResource(R.string.btn_open_background), fontSize = 12.sp)
                    }

                    if (item.hasContentIntent) {
                        OutlinedButton(
                            onClick = onOpenApp,
                            border = BorderStroke(1.dp, Line),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Muted),
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(stringResource(R.string.btn_open_app), fontSize = 12.sp)
                        }
                    }

                    item.quickActions.take(2).forEach { qa ->
                        OutlinedButton(
                            onClick = { onTriggerQuickAction(qa.actionIndex) },
                            border = BorderStroke(1.dp, Line),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Bone),
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(qa.title, fontSize = 12.sp)
                        }
                    }
                }

                OutlinedButton(
                    onClick = onIgnoreSender,
                    border = BorderStroke(1.dp, Copper.copy(alpha = 0.55f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = CopperHot),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("ignore_sender_${item.id}"),
                ) {
                    Icon(Icons.Filled.NotificationsOff, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(stringResource(R.string.btn_ignore_sender), fontSize = 12.sp)
                }
            }

            AnimatedVisibility(visible = replyBoxOpen && item.canReply) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextField(
                        value = draftReply,
                        onValueChange = { draftReply = it.take(500) },
                        placeholder = { Text(stringResource(R.string.notif_reply_placeholder), color = Muted, fontSize = 13.sp) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = {
                            if (draftReply.isNotBlank()) {
                                onSendReply(draftReply)
                                draftReply = ""
                                replyBoxOpen = false
                            }
                        }),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Ink,
                            unfocusedContainerColor = Ink,
                            focusedTextColor = Bone,
                            unfocusedTextColor = Bone,
                            cursorColor = Aqua,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            if (draftReply.isNotBlank()) {
                                onSendReply(draftReply)
                                draftReply = ""
                                replyBoxOpen = false
                            }
                        },
                        enabled = draftReply.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Aqua,
                            contentColor = AquaInk,
                        ),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = stringResource(R.string.btn_send_reply), modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}
