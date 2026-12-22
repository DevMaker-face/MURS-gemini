package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import com.example.capabilities.documents.AnalyzedDocumentRecord
import com.example.capabilities.documents.DocumentAccessPolicy
import com.example.capabilities.documents.DocumentAccessRule
import com.example.capabilities.documents.PendingSharedDocument
import com.example.ui.theme.Aqua
import com.example.ui.theme.AquaInk
import com.example.ui.theme.Bone
import com.example.ui.theme.Copper
import com.example.ui.theme.CopperHot
import com.example.ui.theme.CopperInk
import com.example.ui.theme.Danger
import com.example.ui.theme.Ink
import com.example.ui.theme.Ink2
import com.example.ui.theme.Line
import com.example.ui.theme.Muted
import com.example.ui.theme.StageMid
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DocumentsSheet(
    visible: Boolean,
    pendingDocuments: List<PendingSharedDocument>,
    analyzedDocuments: List<AnalyzedDocumentRecord>,
    documentRules: List<DocumentAccessRule>,
    analyzingDocumentId: String?,
    errorMessage: String?,
    onPickFile: () -> Unit,
    onApprove: (PendingSharedDocument, rememberAlways: Boolean, ruleTargetOverride: String) -> Unit,
    onDeny: (PendingSharedDocument, rememberNever: Boolean, ruleTargetOverride: String) -> Unit,
    onSetRule: (String, DocumentAccessPolicy) -> Unit,
    onDeleteRule: (String) -> Unit,
    onPresentRecord: (AnalyzedDocumentRecord) -> Unit,
    onAskRecord: (AnalyzedDocumentRecord) -> Unit,
    onReadRecordAloud: (AnalyzedDocumentRecord) -> Unit,
    onDeleteRecord: (String) -> Unit,
    onCancelAnalysis: () -> Unit = {},
    onDismissError: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var newRuleTarget by remember { mutableStateOf("") }
    var addRuleOpen by remember { mutableStateOf(false) }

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
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .background(Aqua.copy(alpha = 0.16f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Description,
                            contentDescription = null,
                            tint = Aqua,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Column {
                        Text(
                            text = stringResource(R.string.docs_sheet_title),
                            style = MaterialTheme.typography.headlineSmall,
                            color = Bone,
                        )
                        Text(
                            text = when {
                                pendingDocuments.isNotEmpty() -> "${pendingDocuments.size} pendiente(s) de tu permiso"
                                analyzedDocuments.isNotEmpty() -> "${analyzedDocuments.size} analizado(s) · ${documentRules.size} regla(s)"
                                else -> "Comparte desde Gmail, WhatsApp o Descargas"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (pendingDocuments.isNotEmpty()) CopperHot else Aqua,
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("close_documents_sheet_button"),
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "Cerrar", tint = Muted)
                }
            }

            // Pick file button + Privacy summary
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onPickFile,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Aqua,
                        contentColor = AquaInk,
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("pick_document_button"),
                ) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.docs_btn_pick_file), fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = { addRuleOpen = !addRuleOpen },
                    border = BorderStroke(1.dp, Line),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Bone),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("toggle_add_doc_rule_button"),
                ) {
                    Icon(Icons.Filled.Shield, contentDescription = null, tint = CopperHot, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Regla A/B", fontSize = 13.sp)
                }
            }

            // Optional inline error
            AnimatedVisibility(visible = !errorMessage.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Danger.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, Danger.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = errorMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = Bone,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = onDismissError) {
                            Icon(Icons.Filled.Close, contentDescription = "Ocultar error", tint = Muted, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            // Inline add-rule form
            AnimatedVisibility(visible = addRuleOpen) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, Copper.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_doc_rule_card"),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Memorizar permiso por remitente o app",
                            style = MaterialTheme.typography.titleSmall,
                            color = Bone,
                            fontWeight = FontWeight.SemiBold,
                        )
                        TextField(
                            value = newRuleTarget,
                            onValueChange = { newRuleTarget = it.take(64) },
                            placeholder = {
                                Text("Ej: Ana, carlos@correo.com, Gmail, WhatsApp", color = Muted, fontSize = 13.sp)
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = {
                                if (newRuleTarget.isNotBlank()) {
                                    onSetRule(newRuleTarget, DocumentAccessPolicy.ALLOW_ALWAYS)
                                    newRuleTarget = ""
                                    addRuleOpen = false
                                }
                            }),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Ink,
                                unfocusedContainerColor = Ink,
                                focusedTextColor = Bone,
                                unfocusedTextColor = Bone,
                                cursorColor = Aqua,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("doc_rule_target_input"),
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = {
                                    if (newRuleTarget.isNotBlank()) {
                                        onSetRule(newRuleTarget, DocumentAccessPolicy.ALLOW_ALWAYS)
                                        newRuleTarget = ""
                                        addRuleOpen = false
                                    }
                                },
                                enabled = newRuleTarget.isNotBlank(),
                                colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = AquaInk),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("doc_rule_allow_button"),
                            ) {
                                Icon(Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Leer siempre", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = {
                                    if (newRuleTarget.isNotBlank()) {
                                        onSetRule(newRuleTarget, DocumentAccessPolicy.DENY_ALWAYS)
                                        newRuleTarget = ""
                                        addRuleOpen = false
                                    }
                                },
                                enabled = newRuleTarget.isNotBlank(),
                                border = BorderStroke(1.dp, CopperHot.copy(alpha = 0.7f)),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = CopperHot),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("doc_rule_deny_button"),
                            ) {
                                Icon(Icons.Filled.Block, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("No leer nunca", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Pending consent items
                if (pendingDocuments.isNotEmpty()) {
                    item(key = "header_pending") {
                        Text(
                            text = "Pendientes de tu permiso",
                            style = MaterialTheme.typography.labelLarge,
                            color = CopperHot,
                        )
                    }
                    items(pendingDocuments, key = { it.id }) { doc ->
                        PendingDocumentConsentCard(
                            doc = doc,
                            isAnalyzing = analyzingDocumentId == doc.id,
                            onApprove = { always, target -> onApprove(doc, always, target) },
                            onDeny = { never, target -> onDeny(doc, never, target) },
                            onCancelAnalysis = onCancelAnalysis,
                        )
                    }
                }

                // Memorized rules section
                if (documentRules.isNotEmpty()) {
                    item(key = "header_rules") {
                        DocumentRulesCard(
                            rules = documentRules,
                            onCyclePolicy = { rule ->
                                val next = when (rule.policy) {
                                    DocumentAccessPolicy.ALLOW_ALWAYS -> DocumentAccessPolicy.DENY_ALWAYS
                                    DocumentAccessPolicy.DENY_ALWAYS -> DocumentAccessPolicy.ASK_FIRST
                                    DocumentAccessPolicy.ASK_FIRST -> DocumentAccessPolicy.ALLOW_ALWAYS
                                }
                                onSetRule(rule.target, next)
                            },
                            onDeleteRule = onDeleteRule,
                        )
                    }
                }

                // Analyzed documents section
                if (analyzedDocuments.isNotEmpty()) {
                    item(key = "header_analyzed") {
                        Text(
                            text = "Explicaciones recientes",
                            style = MaterialTheme.typography.labelLarge,
                            color = Aqua,
                        )
                    }
                    items(analyzedDocuments, key = { it.id }) { record ->
                        AnalyzedDocumentCard(
                            record = record,
                            onPresent = { onPresentRecord(record) },
                            onAsk = { onAskRecord(record) },
                            onReadAloud = { onReadRecordAloud(record) },
                            onDelete = { onDeleteRecord(record.id) },
                        )
                    }
                }

                // Empty state
                if (pendingDocuments.isEmpty() && analyzedDocuments.isEmpty()) {
                    item(key = "empty_docs") {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = StageMid,
                            border = BorderStroke(1.dp, Line),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Lock,
                                    contentDescription = null,
                                    tint = Aqua,
                                    modifier = Modifier.size(30.dp),
                                )
                                Text(
                                    text = stringResource(R.string.docs_empty_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = Bone,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = stringResource(R.string.docs_empty_body),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Muted,
                                )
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
private fun PendingDocumentConsentCard(
    doc: PendingSharedDocument,
    isAnalyzing: Boolean,
    onApprove: (rememberAlways: Boolean, ruleTarget: String) -> Unit,
    onDeny: (rememberNever: Boolean, ruleTarget: String) -> Unit,
    onCancelAnalysis: () -> Unit,
) {
    var ruleTarget by remember(doc.id) { mutableStateOf(doc.effectiveRuleTarget) }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = StageMid,
        border = BorderStroke(1.5.dp, CopperHot.copy(alpha = 0.7f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("pending_doc_card_${doc.id}"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = CopperHot.copy(alpha = 0.18f),
                    border = BorderStroke(1.dp, CopperHot.copy(alpha = 0.65f)),
                ) {
                    Text(
                        text = doc.typeBadge,
                        style = MaterialTheme.typography.labelSmall,
                        color = CopperHot,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = doc.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        color = Bone,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${doc.sourceApp} · ${doc.formattedSize}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted,
                    )
                }
            }

            if (doc.subjectHint.isNotBlank()) {
                Text(
                    text = "Asunto: ${doc.subjectHint}",
                    style = MaterialTheme.typography.bodySmall,
                    color = Bone.copy(alpha = 0.85f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Explicit privacy reassurance before opening URI
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Ink,
                border = BorderStroke(1.dp, Line),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = Aqua,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.docs_privacy_untouched_note),
                        style = MaterialTheme.typography.labelSmall,
                        color = Muted,
                    )
                }
            }

            // Editable origin/sender label for memorization
            TextField(
                value = ruleTarget,
                onValueChange = { ruleTarget = it.take(64) },
                label = { Text("Origen/remitente a memorizar", fontSize = 11.sp) },
                singleLine = true,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Ink,
                    unfocusedContainerColor = Ink,
                    focusedTextColor = Bone,
                    unfocusedTextColor = Bone,
                    focusedLabelColor = Aqua,
                    unfocusedLabelColor = Muted,
                    cursorColor = Aqua,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("pending_doc_origin_input_${doc.id}"),
            )

            if (isAnalyzing) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                ) {
                    CircularProgressIndicator(
                        color = Aqua,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "Leyendo y resumiendo puntos importantes…",
                        style = MaterialTheme.typography.bodySmall,
                        color = Aqua,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = onCancelAnalysis,
                        border = BorderStroke(1.dp, CopperHot.copy(alpha = 0.7f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = CopperHot),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("doc_cancel_analysis_${doc.id}"),
                    ) {
                        Text("Cancelar", fontSize = 12.sp)
                    }
                }
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { onApprove(false, ruleTarget) },
                        colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = AquaInk),
                        contentPadding = PaddingValues(horizontal = 14.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("doc_allow_once_${doc.id}"),
                    ) {
                        Text("Leer una vez", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { onApprove(true, ruleTarget) },
                        border = BorderStroke(1.dp, Aqua.copy(alpha = 0.7f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Aqua),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("doc_allow_always_${doc.id}"),
                    ) {
                        Icon(Icons.Filled.VerifiedUser, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Leer siempre", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { onDeny(false, ruleTarget) },
                        border = BorderStroke(1.dp, Line),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Bone),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("doc_deny_once_${doc.id}"),
                    ) {
                        Text("No tocar", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { onDeny(true, ruleTarget) },
                        border = BorderStroke(1.dp, CopperHot.copy(alpha = 0.7f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = CopperHot),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("doc_deny_always_${doc.id}"),
                    ) {
                        Icon(Icons.Filled.Block, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Nunca de aquí", fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DocumentRulesCard(
    rules: List<DocumentAccessRule>,
    onCyclePolicy: (DocumentAccessRule) -> Unit,
    onDeleteRule: (String) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = StageMid,
        border = BorderStroke(1.dp, Line),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("doc_rules_card"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Permisos memorizados (toca para cambiar)",
                style = MaterialTheme.typography.labelSmall,
                color = Muted,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rules.forEach { rule ->
                    val accent = when (rule.policy) {
                        DocumentAccessPolicy.ALLOW_ALWAYS -> Aqua
                        DocumentAccessPolicy.DENY_ALWAYS -> CopperHot
                        DocumentAccessPolicy.ASK_FIRST -> Muted
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Ink,
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.7f)),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clickable { onCyclePolicy(rule) }
                            .testTag("doc_rule_chip_${rule.id}"),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(start = 12.dp),
                        ) {
                            Icon(
                                imageVector = when (rule.policy) {
                                    DocumentAccessPolicy.ALLOW_ALWAYS -> Icons.Filled.CheckCircle
                                    DocumentAccessPolicy.DENY_ALWAYS -> Icons.Filled.Block
                                    DocumentAccessPolicy.ASK_FIRST -> Icons.Filled.Shield
                                },
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = "${rule.target} · ${rule.policy.labelEs}",
                                style = MaterialTheme.typography.labelSmall,
                                color = accent,
                            )
                            IconButton(
                                onClick = { onDeleteRule(rule.id) },
                                modifier = Modifier.testTag("delete_doc_rule_${rule.id}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Borrar regla de ${rule.target}",
                                    tint = Muted,
                                    modifier = Modifier.size(14.dp),
                                )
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
private fun AnalyzedDocumentCard(
    record: AnalyzedDocumentRecord,
    onPresent: () -> Unit,
    onAsk: () -> Unit,
    onReadAloud: () -> Unit,
    onDelete: () -> Unit,
) {
    val timeLabel = remember(record.analyzedAtMs) {
        SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(record.analyzedAtMs))
    }
    var expanded by remember(record.id) { mutableStateOf(true) }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = StageMid,
        border = BorderStroke(1.dp, Aqua.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("analyzed_doc_card_${record.id}"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Aqua.copy(alpha = 0.16f),
                    ) {
                        Text(
                            text = record.typeBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = Aqua,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = record.displayName,
                            style = MaterialTheme.typography.titleSmall,
                            color = Bone,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val origin = record.senderHint.ifBlank { record.sourceApp }
                        Text(
                            text = "$origin · $timeLabel",
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                        )
                    }
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_analyzed_doc_${record.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = "Eliminar resumen",
                        tint = Muted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Text(
                text = record.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = Bone,
            )

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (record.keyPoints.isNotEmpty()) {
                        Text(
                            text = "Puntos importantes",
                            style = MaterialTheme.typography.labelSmall,
                            color = Aqua,
                            fontWeight = FontWeight.SemiBold,
                        )
                        record.keyPoints.forEach { pt ->
                            Text(
                                text = "• $pt",
                                style = MaterialTheme.typography.bodySmall,
                                color = Bone.copy(alpha = 0.92f),
                            )
                        }
                    }
                    if (record.datesAndNumbers.isNotEmpty()) {
                        Text(
                            text = "Fechas y cifras clave",
                            style = MaterialTheme.typography.labelSmall,
                            color = CopperHot,
                            fontWeight = FontWeight.SemiBold,
                        )
                        record.datesAndNumbers.forEach { item ->
                            Text(
                                text = "· $item",
                                style = MaterialTheme.typography.bodySmall,
                                color = Bone.copy(alpha = 0.92f),
                            )
                        }
                    }
                    if (record.suggestedNextStep.isNotBlank()) {
                        Text(
                            text = "Siguiente paso: ${record.suggestedNextStep}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Aqua.copy(alpha = 0.92f),
                        )
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onReadAloud,
                    border = BorderStroke(1.dp, Line),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Bone),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, tint = CopperHot, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Escuchar", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = onAsk,
                    border = BorderStroke(1.dp, Aqua.copy(alpha = 0.6f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Aqua),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Filled.ChatBubbleOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Preguntar", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = onPresent,
                    border = BorderStroke(1.dp, Line),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Bone),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Aqua, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Presentar", fontSize = 12.sp)
                }
            }
        }
    }
}
