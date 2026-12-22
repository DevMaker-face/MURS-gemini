package com.example.ui.components

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WorkOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.capabilities.networking.AuthorizedUserContact
import com.example.capabilities.networking.BoardReply
import com.example.capabilities.networking.BulletinKind
import com.example.capabilities.networking.CandidateStatus
import com.example.capabilities.networking.CircleBulletinPost
import com.example.capabilities.networking.ContactAuthStatus
import com.example.capabilities.networking.IncomingContactAuthRequest
import com.example.capabilities.networking.NetworkingCandidate
import com.example.capabilities.networking.NetworkingRequest
import com.example.capabilities.networking.NetworkingRequestStatus
import com.example.capabilities.networking.ProfileEvidenceSource
import com.example.capabilities.networking.ProfileResearchSettings
import com.example.capabilities.networking.ProfileSuggestion
import com.example.capabilities.networking.ProgressiveProfileBuilder
import com.example.capabilities.networking.UserNetworkingMatcher
import com.example.capabilities.networking.UserNetworkingState
import com.example.capabilities.networking.UserPrivateContactInfo
import com.example.capabilities.networking.UserPublicNetworkingProfile
import com.example.ui.theme.Aqua
import com.example.ui.theme.AquaInk
import com.example.ui.theme.Bone
import com.example.ui.theme.Copper
import com.example.ui.theme.CopperHot
import com.example.ui.theme.CopperInk
import com.example.ui.theme.Danger
import com.example.ui.theme.Ink2
import com.example.ui.theme.Line
import com.example.ui.theme.Muted
import com.example.ui.theme.StageMid

private val DECLINE_REASON_CHIPS = listOf(
    "Sin disponibilidad",
    "Fuera de zona",
    "No tomo ese trabajo",
    "Prefiero no decirlo",
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NetworkingSheet(
    visible: Boolean,
    state: UserNetworkingState,
    onSearchService: (String) -> Unit,
    onRequestCandidateContact: (requestId: String, candidatePeerId: String) -> Unit,
    onDeclineCandidate: (requestId: String, candidatePeerId: String, reason: String) -> Unit,
    onAuthorizeIncoming: (requestId: String) -> Unit,
    onBeginDeclineIncoming: (requestId: String) -> Unit,
    onFinalizeDeclineIncoming: (requestId: String, reason: String) -> Unit,
    onDismissRequest: (requestId: String) -> Unit,
    onSavePublicProfile: (UserPublicNetworkingProfile, announce: Boolean) -> Unit,
    onSavePrivateContact: (UserPrivateContactInfo) -> Unit,
    onRemoveUserContact: (contactId: String) -> Unit = {},
    onApproveSuggestion: (suggestionId: String) -> Unit = {},
    onApproveLocalSuggestions: () -> Unit = {},
    onRejectSuggestion: (suggestionId: String, blockDomain: Boolean) -> Unit = { _, _ -> },
    onUpdateResearchSettings: ((ProfileResearchSettings) -> ProfileResearchSettings) -> Unit = {},
    onScanHistoryForProfile: () -> Unit = {},
    onRunWebResearchNow: () -> Unit = {},
    onlineMurPeersCount: Int = 0,
    onPublishBulletinPost: (kind: BulletinKind, title: String, summary: String) -> Unit = { _, _, _ -> },
    onPublishJobSearchFromProfile: () -> Unit = {},
    onSyncBulletinBoard: () -> Unit = {},
    onRemoveBulletinPost: (postId: String) -> Unit = {},
    onRequestContactForBoardReply: (post: CircleBulletinPost, reply: BoardReply) -> Unit = { _, _ -> },
    onRequestContactForBoardPost: (post: CircleBulletinPost) -> Unit = {},
    onDeliverDeferredNow: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTab by remember { mutableIntStateOf(0) }
    var requestsSubView by remember { mutableIntStateOf(0) } // 0 = Solicitudes, 1 = Tablón
    val pendingDeferred = remember(state.deferredAlerts) {
        state.deferredAlerts.filter { it.deliveredAtMs == 0L }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Ink2,
        contentColor = Bone,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 680.dp)
                .navigationBarsPadding()
                .testTag("networking_sheet"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(imageVector = Icons.Filled.Groups, contentDescription = null, tint = Aqua)
                    Column {
                        Text(
                            text = stringResource(R.string.networking_sheet_title),
                            style = MaterialTheme.typography.headlineSmall,
                            color = Bone,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = when {
                                state.activeAuthPending != null -> "Autorización prioritaria pendiente"
                                state.pendingCount > 0 -> "${state.pendingCount} pendiente(s) · Prioridad alta"
                                else -> "${state.userContacts.size} contacto(s) del usuario · ${state.peerProfiles.size} MUR(s) en red"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (state.pendingCount > 0) CopperHot else Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("networking_close_button"),
                ) {
                    Icon(imageVector = Icons.Filled.Close, contentDescription = "Cerrar", tint = Muted)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            val tabs = listOf(
                stringResource(R.string.networking_tab_requests) +
                    if (state.pendingCount > 0) " (${state.pendingCount})" else "",
                stringResource(R.string.networking_tab_contacts) +
                    if (state.userContacts.isNotEmpty()) " (${state.userContacts.size})" else "",
                stringResource(R.string.networking_tab_profile) +
                    if (state.pendingSuggestionsCount > 0) " (${state.pendingSuggestionsCount})" else "",
                stringResource(R.string.networking_tab_circle) +
                    if (state.peerProfiles.isNotEmpty()) " (${state.peerProfiles.size})" else "",
            )
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = Ink2,
                contentColor = Bone,
                indicator = { positions ->
                    if (selectedTab in positions.indices) {
                        TabRowDefaults.SecondaryIndicator(
                            modifier = Modifier.tabIndicatorOffset(positions[selectedTab]),
                            color = Aqua,
                        )
                    }
                },
            ) {
                tabs.forEachIndexed { idx, title ->
                    Tab(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        text = {
                            Text(
                                text = title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = if (selectedTab == idx) Aqua else Muted,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        },
                        modifier = Modifier.testTag("networking_tab_$idx"),
                    )
                }
            }

            when (selectedTab) {
                0 -> Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val activeBoardCount = state.activeBulletinCount
                        listOf(
                            0 to ("Solicitudes" + if (state.pendingCount > 0) " (${state.pendingCount})" else ""),
                            1 to ("Tablón" + if (activeBoardCount > 0) " ($activeBoardCount)" else ""),
                        ).forEach { (idx, label) ->
                            val selected = requestsSubView == idx
                            FilterChip(
                                selected = selected,
                                onClick = { requestsSubView = idx },
                                label = {
                                    Text(
                                        text = label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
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
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag(if (idx == 0) "networking_subtab_requests" else "networking_subtab_board"),
                            )
                        }
                    }

                    if (requestsSubView == 0) {
                        NetworkingRequestsTab(
                            state = state,
                            pendingDeferredCount = pendingDeferred.size,
                            onDeliverDeferredNow = onDeliverDeferredNow,
                            onSearchService = onSearchService,
                            onRequestCandidateContact = onRequestCandidateContact,
                            onDeclineCandidate = onDeclineCandidate,
                            onAuthorizeIncoming = onAuthorizeIncoming,
                            onBeginDeclineIncoming = onBeginDeclineIncoming,
                            onFinalizeDeclineIncoming = onFinalizeDeclineIncoming,
                            onDismissRequest = onDismissRequest,
                        )
                    } else {
                        NetworkingBulletinBoardView(
                            posts = state.bulletinPosts,
                            replies = state.boardReplies,
                            profileConfigured = state.localPublicProfile.isConfigured,
                            onlineMurPeersCount = onlineMurPeersCount,
                            onPublishPost = onPublishBulletinPost,
                            onPublishJobSearchFromProfile = onPublishJobSearchFromProfile,
                            onSyncBoard = onSyncBulletinBoard,
                            onRemovePost = onRemoveBulletinPost,
                            onRequestContactForReply = { post, reply ->
                                onRequestContactForBoardReply(post, reply)
                                requestsSubView = 0
                            },
                            onRequestContactForPost = { post ->
                                onRequestContactForBoardPost(post)
                                requestsSubView = 0
                            },
                        )
                    }
                }

                1 -> NetworkingUserContactsTab(
                    userContacts = state.userContacts,
                    onRemoveContact = onRemoveUserContact,
                )

                2 -> NetworkingProfileTab(
                    publicProfile = state.localPublicProfile,
                    privateContact = state.localPrivateContact,
                    suggestions = state.profileSuggestions,
                    completenessPercent = state.profileCompletenessPercent,
                    researchSettings = state.researchSettings,
                    isResearching = state.isResearchingProfile,
                    onApproveSuggestion = onApproveSuggestion,
                    onApproveLocalSuggestions = onApproveLocalSuggestions,
                    onRejectSuggestion = onRejectSuggestion,
                    onUpdateResearchSettings = onUpdateResearchSettings,
                    onScanHistory = onScanHistoryForProfile,
                    onRunWebResearchNow = onRunWebResearchNow,
                    onSavePublicProfile = onSavePublicProfile,
                    onSavePrivateContact = onSavePrivateContact,
                )

                else -> NetworkingCircleTab(
                    peerProfiles = state.peerProfiles,
                    onSearchService = { q ->
                        onSearchService(q)
                        selectedTab = 0
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NetworkingRequestsTab(
    state: UserNetworkingState,
    pendingDeferredCount: Int,
    onDeliverDeferredNow: () -> Unit,
    onSearchService: (String) -> Unit,
    onRequestCandidateContact: (String, String) -> Unit,
    onDeclineCandidate: (String, String, String) -> Unit,
    onAuthorizeIncoming: (String) -> Unit,
    onBeginDeclineIncoming: (String) -> Unit,
    onFinalizeDeclineIncoming: (String, String) -> Unit,
    onDismissRequest: (String) -> Unit,
) {
    var searchQuery by remember { mutableStateOf("") }
    val pendingIncoming = remember(state.incomingAuthRequests) {
        state.incomingAuthRequests.filter {
            it.status == ContactAuthStatus.PENDING_USER_AUTH || it.status == ContactAuthStatus.AWAITING_DECLINE_REASON
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (pendingDeferredCount > 0) {
            item(key = "deferred_banner") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Copper.copy(alpha = 0.22f),
                    border = BorderStroke(1.dp, CopperHot.copy(alpha = 0.55f)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Schedule,
                            contentDescription = null,
                            tint = CopperHot,
                            modifier = Modifier.size(20.dp),
                        )
                        Text(
                            text = "$pendingDeferredCount aviso(s) programado(s) para cuando tomes el móvil.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Bone,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = onDeliverDeferredNow,
                            border = BorderStroke(1.dp, CopperHot),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("networking_deliver_deferred_button"),
                        ) {
                            Text("Ver ahora", color = CopperHot, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }

        // Quick search bar
        item(key = "search_bar") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Buscar servicio… ej. reparación eléctrica", color = Muted) },
                    leadingIcon = {
                        Icon(imageVector = Icons.Filled.Search, contentDescription = null, tint = Aqua)
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            if (searchQuery.isNotBlank()) {
                                onSearchService(searchQuery.trim())
                                searchQuery = ""
                            }
                        },
                    ),
                    colors = networkingFieldColors(),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("networking_search_input"),
                )
                Button(
                    onClick = {
                        if (searchQuery.isNotBlank()) {
                            onSearchService(searchQuery.trim())
                            searchQuery = ""
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = AquaInk),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    modifier = Modifier
                        .heightIn(min = 52.dp)
                        .testTag("networking_search_button"),
                ) {
                    Icon(imageVector = Icons.AutoMirrored.Filled.Send, contentDescription = "Buscar en círculo", modifier = Modifier.size(18.dp))
                }
            }
        }

        // Priority incoming contact authorization requests
        if (pendingIncoming.isNotEmpty()) {
            item(key = "incoming_header") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(imageVector = Icons.Filled.PriorityHigh, contentDescription = null, tint = CopperHot, modifier = Modifier.size(18.dp))
                    Text(
                        text = "Solicitudes prioritarias de tu contacto",
                        style = MaterialTheme.typography.titleSmall,
                        color = CopperHot,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            items(pendingIncoming, key = { "auth_${it.requestId}_${it.requesterPeerId}" }) { auth ->
                IncomingAuthCard(
                    auth = auth,
                    hasPrivateContact = state.localPrivateContact.hasAnyContact,
                    onAuthorize = { onAuthorizeIncoming(auth.requestId) },
                    onBeginDecline = { onBeginDeclineIncoming(auth.requestId) },
                    onFinalizeDecline = { reason -> onFinalizeDeclineIncoming(auth.requestId, reason) },
                )
            }
        }

        // Active outgoing searches
        if (state.requests.isEmpty() && pendingIncoming.isEmpty()) {
            item(key = "empty_requests") {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, Line),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Sin búsquedas activas",
                            style = MaterialTheme.typography.titleSmall,
                            color = Bone,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Pide por voz o aquí arriba un servicio (ej. \"servicio reparación eléctrica\"). MUR consultará con prioridad a los MUR de tu círculo y también detectará necesidades si le pides mirar una avería con la cámara.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted,
                        )
                    }
                }
            }
        } else {
            items(state.requests, key = { it.id }) { req ->
                NetworkingRequestCard(
                    request = req,
                    onRequestCandidate = { peerId -> onRequestCandidateContact(req.id, peerId) },
                    onDeclineCandidate = { peerId, reason -> onDeclineCandidate(req.id, peerId, reason) },
                    onDismiss = { onDismissRequest(req.id) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IncomingAuthCard(
    auth: IncomingContactAuthRequest,
    hasPrivateContact: Boolean,
    onAuthorize: () -> Unit,
    onBeginDecline: () -> Unit,
    onFinalizeDecline: (String) -> Unit,
) {
    var reasonInput by remember(auth.requestId) { mutableStateOf("") }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Copper.copy(alpha = 0.2f),
        border = BorderStroke(1.2.dp, CopperHot),
        modifier = Modifier.testTag("networking_auth_card_${auth.requestId}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(imageVector = Icons.Filled.Lock, contentDescription = null, tint = CopperHot, modifier = Modifier.size(18.dp))
                Text(
                    text = "${auth.requesterUserName} (vía ${auth.requesterMurName})",
                    style = MaterialTheme.typography.titleSmall,
                    color = Bone,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = "Solicita tus datos de contacto por: \"${auth.needSummary}\". Solo se enviarán si lo autorizas.",
                style = MaterialTheme.typography.bodySmall,
                color = Bone.copy(alpha = 0.9f),
            )
            if (!hasPrivateContact) {
                Text(
                    text = "Aún no tienes teléfono, WhatsApp ni correo guardado en la pestaña Mi perfil.",
                    style = MaterialTheme.typography.labelSmall,
                    color = Danger,
                )
            }

            if (auth.status == ContactAuthStatus.AWAITING_DECLINE_REASON) {
                Text(
                    text = "¿Qué motivo o razón quieres enviarle?",
                    style = MaterialTheme.typography.labelMedium,
                    color = CopperHot,
                    fontWeight = FontWeight.Medium,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DECLINE_REASON_CHIPS.forEach { chip ->
                        FilterChip(
                            selected = reasonInput == chip,
                            onClick = { reasonInput = chip },
                            label = { Text(chip, maxLines = 1) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CopperHot.copy(alpha = 0.25f),
                                selectedLabelColor = Bone,
                                labelColor = Muted,
                            ),
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
                OutlinedTextField(
                    value = reasonInput,
                    onValueChange = { reasonInput = it },
                    placeholder = { Text("Escribe el motivo…", color = Muted) },
                    singleLine = true,
                    colors = networkingFieldColors(),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("networking_decline_reason_input"),
                )
                Button(
                    onClick = { onFinalizeDecline(reasonInput) },
                    colors = ButtonDefaults.buttonColors(containerColor = CopperHot, contentColor = CopperInk),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("networking_send_decline_reason_button"),
                ) {
                    Text("Enviar negativa con motivo")
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onAuthorize,
                        enabled = hasPrivateContact,
                        colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = AquaInk),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("networking_authorize_button"),
                    ) {
                        Text("Autorizar", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onBeginDecline,
                        border = BorderStroke(1.dp, CopperHot),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("networking_decline_button"),
                    ) {
                        Text("Denegar", color = CopperHot, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun NetworkingRequestCard(
    request: NetworkingRequest,
    onRequestCandidate: (String) -> Unit,
    onDeclineCandidate: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val sourceBadge = when (request.source) {
        "vision_detected" -> "Cámara"
        "chat_detected" -> "Detectado"
        else -> "Solicitud"
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = StageMid,
        border = BorderStroke(1.dp, Line),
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = request.query,
                        style = MaterialTheme.typography.titleSmall,
                        color = Bone,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "$sourceBadge · ${request.status.labelEs}",
                        style = MaterialTheme.typography.labelSmall,
                        color = when (request.status) {
                            NetworkingRequestStatus.RESOLVED -> Aqua
                            NetworkingRequestStatus.CANDIDATES_READY -> CopperHot
                            else -> Muted
                        },
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("networking_dismiss_req_${request.id}"),
                ) {
                    Icon(imageVector = Icons.Filled.DeleteOutline, contentDescription = "Eliminar búsqueda", tint = Muted)
                }
            }

            if (request.candidates.isEmpty()) {
                Text(
                    text = "Consultando a los MUR aprobados en tu círculo…",
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted,
                )
            } else {
                request.candidates.forEach { cand ->
                    CandidateRow(
                        candidate = cand,
                        onRequestContact = { onRequestCandidate(cand.peerId) },
                        onDecline = { onDeclineCandidate(cand.peerId, "") },
                        onCopyContact = { text -> clipboard.setText(AnnotatedString(text)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun CandidateRow(
    candidate: NetworkingCandidate,
    onRequestContact: () -> Unit,
    onDecline: () -> Unit,
    onCopyContact: (String) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Ink2,
        border = BorderStroke(
            1.dp,
            when (candidate.status) {
                CandidateStatus.CONTACT_GRANTED -> Aqua.copy(alpha = 0.7f)
                CandidateStatus.CONTACT_REQUESTED -> CopperHot.copy(alpha = 0.6f)
                else -> Line
            },
        ),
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
                        text = candidate.userPublicName,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Bone,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (candidate.headline.isNotBlank()) {
                        Text(
                            text = candidate.headline,
                            style = MaterialTheme.typography.bodySmall,
                            color = Muted,
                        )
                    }
                    Text(
                        text = "Vía MUR: ${candidate.murName.ifBlank { "Enjambre" }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = Aqua.copy(alpha = 0.85f),
                    )
                }
                Text(
                    text = candidate.status.labelEs,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (candidate.status == CandidateStatus.CONTACT_GRANTED) Aqua else CopperHot,
                )
            }

            if (candidate.servicesOffered.isNotEmpty() || candidate.zoneOrCity.isNotBlank()) {
                val meta = buildList {
                    if (candidate.servicesOffered.isNotEmpty()) add(candidate.servicesOffered.take(3).joinToString(", "))
                    if (candidate.zoneOrCity.isNotBlank()) add(candidate.zoneOrCity)
                    if (candidate.availability.isNotBlank()) add(candidate.availability)
                }.joinToString(" · ")
                Text(text = meta, style = MaterialTheme.typography.labelSmall, color = Muted)
            }

            when (candidate.status) {
                CandidateStatus.OFFERED -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onRequestContact,
                            colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = AquaInk),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("networking_request_contact_${candidate.peerId}"),
                        ) {
                            Text("Solicitar contacto", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = onDecline,
                            border = BorderStroke(1.dp, Line),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("networking_decline_cand_${candidate.peerId}"),
                        ) {
                            Text("Descartar", color = Muted, maxLines = 1)
                        }
                    }
                }

                CandidateStatus.CONTACT_GRANTED -> {
                    val contact = candidate.sharedContact
                    if (contact != null) {
                        val formatted = contact.formattedForUser()
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Aqua.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, Aqua.copy(alpha = 0.45f)),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(imageVector = Icons.Filled.CheckCircle, contentDescription = null, tint = Aqua, modifier = Modifier.size(18.dp))
                                Text(
                                    text = formatted,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Bone,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = { onCopyContact(formatted) },
                                    modifier = Modifier.testTag("networking_copy_contact_${candidate.peerId}"),
                                ) {
                                    Icon(imageVector = Icons.Filled.ContentCopy, contentDescription = "Copiar contacto", tint = Aqua)
                                }
                            }
                        }
                    }
                }

                CandidateStatus.CONTACT_DENIED_BY_PEER -> {
                    if (candidate.peerDeclineReason.isNotBlank()) {
                        Text(
                            text = "Motivo: ${candidate.peerDeclineReason}",
                            style = MaterialTheme.typography.bodySmall,
                            color = CopperHot,
                        )
                    }
                }

                else -> Unit
            }
        }
    }
}

@Composable
private fun NetworkingProfileTab(
    publicProfile: UserPublicNetworkingProfile,
    privateContact: UserPrivateContactInfo,
    suggestions: List<ProfileSuggestion>,
    completenessPercent: Int,
    researchSettings: ProfileResearchSettings,
    isResearching: Boolean,
    onApproveSuggestion: (String) -> Unit,
    onApproveLocalSuggestions: () -> Unit,
    onRejectSuggestion: (String, Boolean) -> Unit,
    onUpdateResearchSettings: ((ProfileResearchSettings) -> ProfileResearchSettings) -> Unit,
    onScanHistory: () -> Unit,
    onRunWebResearchNow: () -> Unit,
    onSavePublicProfile: (UserPublicNetworkingProfile, Boolean) -> Unit,
    onSavePrivateContact: (UserPrivateContactInfo) -> Unit,
) {
    var manualExpanded by remember { mutableStateOf(false) }
    var displayName by remember(publicProfile.publicDisplayName) { mutableStateOf(publicProfile.publicDisplayName) }
    var headline by remember(publicProfile.headline) { mutableStateOf(publicProfile.headline) }
    var servicesText by remember(publicProfile.servicesOffered) { mutableStateOf(publicProfile.servicesOffered.joinToString(", ")) }
    var skillsText by remember(publicProfile.skills) { mutableStateOf(publicProfile.skills.joinToString(", ")) }
    var knowledgeText by remember(publicProfile.knowledgeAreas) { mutableStateOf(publicProfile.knowledgeAreas.joinToString(", ")) }
    var zone by remember(publicProfile.zoneOrCity) { mutableStateOf(publicProfile.zoneOrCity) }
    var availability by remember(publicProfile.availability) { mutableStateOf(publicProfile.availability) }
    var bio by remember(publicProfile.bio) { mutableStateOf(publicProfile.bio) }
    var discoverable by remember(publicProfile.discoverableInCircle) { mutableStateOf(publicProfile.discoverableInCircle) }

    var phone by remember(privateContact.phone) { mutableStateOf(privateContact.phone) }
    var whatsapp by remember(privateContact.whatsapp) { mutableStateOf(privateContact.whatsapp) }
    var email by remember(privateContact.email) { mutableStateOf(privateContact.email) }
    var channel by remember(privateContact.preferredChannel) { mutableStateOf(privateContact.preferredChannel) }
    var note by remember(privateContact.extraNote) { mutableStateOf(privateContact.extraNote) }

    val safeQueryPreview = remember(publicProfile) {
        ProgressiveProfileBuilder.buildSafeResearchQuery(publicProfile)
    }
    val localPendingCount = remember(suggestions) {
        suggestions.count { it.source != ProfileEvidenceSource.WEB_RESEARCH }
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Auto-built progressive profile summary card
        item(key = "progressive_summary") {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = StageMid,
                border = BorderStroke(1.dp, Aqua.copy(alpha = 0.45f)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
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
                            Icon(imageVector = Icons.Filled.AutoAwesome, contentDescription = null, tint = Aqua, modifier = Modifier.size(18.dp))
                            Text(
                                text = "Perfil construido por MUR",
                                style = MaterialTheme.typography.titleSmall,
                                color = Bone,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Text(
                            text = "$completenessPercent%",
                            style = MaterialTheme.typography.labelLarge,
                            color = Aqua,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { completenessPercent / 100f },
                        color = Aqua,
                        trackColor = Line,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = if (publicProfile.isConfigured) {
                            publicProfile.compactSummary()
                        } else {
                            "No necesitas rellenar formularios: MUR irá armando tu perfil laboral con tus charlas reales y tu memoria. Solo aprueba lo que sea correcto."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (publicProfile.isConfigured) Bone.copy(alpha = 0.9f) else Muted,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onScanHistory,
                            border = BorderStroke(1.dp, Aqua.copy(alpha = 0.6f)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("networking_scan_history_button"),
                        ) {
                            Text("Escanear historial", color = Aqua, maxLines = 1)
                        }
                        if (localPendingCount > 0) {
                            Button(
                                onClick = onApproveLocalSuggestions,
                                colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = AquaInk),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("networking_approve_local_button"),
                            ) {
                                Text("Aprobar ($localPendingCount)", maxLines = 1)
                            }
                        }
                    }
                }
            }
        }

        // 2. Verification inbox (real history + anti-homonym web findings)
        if (suggestions.isNotEmpty()) {
            item(key = "suggestions_header") {
                Text(
                    text = "Datos propuestos por MUR para verificar (${suggestions.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = CopperHot,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            items(suggestions, key = { it.id }) { sug ->
                val isWeb = sug.source == ProfileEvidenceSource.WEB_RESEARCH
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isWeb) Copper.copy(alpha = 0.16f) else StageMid,
                    border = BorderStroke(1.dp, if (isWeb) CopperHot.copy(alpha = 0.6f) else Line),
                    modifier = Modifier.testTag("networking_suggestion_card_${sug.id}"),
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
                            Text(
                                text = "${sug.field.labelEs}: ${sug.value}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Bone,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${sug.confidence}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isWeb) CopperHot else Aqua,
                            )
                        }
                        Text(
                            text = buildString {
                                append(sug.source.labelEs)
                                if (sug.sourceDomain.isNotBlank()) append(" · ${sug.sourceDomain}")
                                if (sug.matchSignals.size >= 2) append(" · Coinciden ${sug.matchSignals.size} señales")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isWeb) CopperHot else Aqua.copy(alpha = 0.85f),
                        )
                        if (sug.evidenceSnippet.isNotBlank()) {
                            Text(
                                text = "\"${sug.evidenceSnippet}\"",
                                style = MaterialTheme.typography.bodySmall,
                                color = Muted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { onApproveSuggestion(sug.id) },
                                colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = AquaInk),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("networking_approve_sug_${sug.id}"),
                            ) {
                                Text("Aprobar", maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = { onRejectSuggestion(sug.id, isWeb && sug.sourceDomain.isNotBlank()) },
                                border = BorderStroke(1.dp, if (isWeb) CopperHot else Line),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("networking_reject_sug_${sug.id}"),
                            ) {
                                Text(
                                    text = if (isWeb && sug.sourceDomain.isNotBlank()) "No soy yo" else "Descartar",
                                    color = if (isWeb) CopperHot else Muted,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. Safe idle/charging web research card
        item(key = "idle_research_card") {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = StageMid,
                border = BorderStroke(1.dp, Line),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(imageVector = Icons.Filled.Public, contentDescription = null, tint = Aqua, modifier = Modifier.size(18.dp))
                        Text(
                            text = "Investigación web en reposo (segura)",
                            style = MaterialTheme.typography.titleSmall,
                            color = Bone,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        text = "Ocasionalmente, solo si lo autorizas, MUR busca tu trayectoria pública en internet cuando el teléfono está cargando y no lo usas. Jamás incluye tu teléfono, correo ni dirección, y nunca publica nada sin tu aprobación.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Permitir investigación en reposo", style = MaterialTheme.typography.bodyMedium, color = Bone)
                        Switch(
                            checked = researchSettings.allowIdleWebResearch,
                            onCheckedChange = { enabled ->
                                onUpdateResearchSettings { it.copy(allowIdleWebResearch = enabled) }
                            },
                            colors = SwitchDefaults.colors(checkedThumbColor = AquaInk, checkedTrackColor = Aqua),
                            modifier = Modifier.testTag("networking_allow_web_research_switch"),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(imageVector = Icons.Filled.BatteryChargingFull, contentDescription = null, tint = Muted, modifier = Modifier.size(16.dp))
                            Text("Solo mientras el móvil carga", style = MaterialTheme.typography.bodySmall, color = Muted)
                        }
                        Switch(
                            checked = researchSettings.requireChargingForWeb,
                            onCheckedChange = { req ->
                                onUpdateResearchSettings { it.copy(requireChargingForWeb = req) }
                            },
                            colors = SwitchDefaults.colors(checkedThumbColor = AquaInk, checkedTrackColor = Aqua),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Solo sin usar ni portar el móvil", style = MaterialTheme.typography.bodySmall, color = Muted)
                        Switch(
                            checked = researchSettings.requireUnattendedForWeb,
                            onCheckedChange = { req ->
                                onUpdateResearchSettings { it.copy(requireUnattendedForWeb = req) }
                            },
                            colors = SwitchDefaults.colors(checkedThumbColor = AquaInk, checkedTrackColor = Aqua),
                        )
                    }
                    if (safeQueryPreview != null) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Ink2,
                            border = BorderStroke(1.dp, Line),
                        ) {
                            Text(
                                text = "Consulta segura: $safeQueryPreview",
                                style = MaterialTheme.typography.labelSmall,
                                color = Aqua.copy(alpha = 0.85f),
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    } else {
                        Text(
                            text = "Para evitar homónimos, MUR necesita primero tu nombre público y al menos un rol o ciudad (obtenidos desde tus charlas o ajuste manual).",
                            style = MaterialTheme.typography.labelSmall,
                            color = CopperHot,
                        )
                    }
                    if (researchSettings.lastResearchStatus.isNotBlank()) {
                        Text(
                            text = "Última revisión: ${researchSettings.lastResearchStatus}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Muted,
                        )
                    }
                    Button(
                        onClick = onRunWebResearchNow,
                        enabled = !isResearching,
                        colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = AquaInk),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("networking_run_web_research_button"),
                    ) {
                        if (isResearching) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = AquaInk, strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Investigando…")
                        } else {
                            Text("Investigar mi perfil público ahora")
                        }
                    }
                }
            }
        }

        // 4. Collapsible optional manual public profile editor
        item(key = "public_card") {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = StageMid,
                border = BorderStroke(1.dp, Line),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        onClick = { manualExpanded = !manualExpanded },
                        color = StageMid,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("networking_toggle_manual_profile"),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(imageVector = Icons.Filled.WorkOutline, contentDescription = null, tint = Aqua, modifier = Modifier.size(18.dp))
                                Text(
                                    text = "Ajustar manualmente (opcional)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = Bone,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Icon(
                                imageVector = if (manualExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = if (manualExpanded) "Contraer" else "Expandir",
                                tint = Muted,
                            )
                        }
                    }
                    if (manualExpanded) {
                    Text(
                        text = "Solo datos de trabajo, habilidades y servicios. Nunca pongas tu teléfono ni correo aquí.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                    OutlinedTextField(
                        value = displayName,
                        onValueChange = { displayName = it },
                        label = { Text("Nombre público") },
                        singleLine = true,
                        colors = networkingFieldColors(),
                        modifier = Modifier.fillMaxWidth().testTag("networking_public_name"),
                    )
                    OutlinedTextField(
                        value = headline,
                        onValueChange = { headline = it },
                        label = { Text("Rol o profesión (ej. Electricista domiciliario)") },
                        singleLine = true,
                        colors = networkingFieldColors(),
                        modifier = Modifier.fillMaxWidth().testTag("networking_public_headline"),
                    )
                    OutlinedTextField(
                        value = servicesText,
                        onValueChange = { servicesText = it },
                        label = { Text("Servicios (separados por coma)") },
                        colors = networkingFieldColors(),
                        modifier = Modifier.fillMaxWidth().testTag("networking_public_services"),
                    )
                    OutlinedTextField(
                        value = skillsText,
                        onValueChange = { skillsText = it },
                        label = { Text("Habilidades (separadas por coma)") },
                        colors = networkingFieldColors(),
                        modifier = Modifier.fillMaxWidth().testTag("networking_public_skills"),
                    )
                    OutlinedTextField(
                        value = knowledgeText,
                        onValueChange = { knowledgeText = it },
                        label = { Text("Conocimientos (separados por coma)") },
                        colors = networkingFieldColors(),
                        modifier = Modifier.fillMaxWidth().testTag("networking_public_knowledge"),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = zone,
                            onValueChange = { zone = it },
                            label = { Text("Zona / ciudad") },
                            singleLine = true,
                            colors = networkingFieldColors(),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = availability,
                            onValueChange = { availability = it },
                            label = { Text("Disponibilidad") },
                            singleLine = true,
                            colors = networkingFieldColors(),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    OutlinedTextField(
                        value = bio,
                        onValueChange = { bio = it },
                        label = { Text("Resumen breve") },
                        colors = networkingFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Visible en mi círculo", style = MaterialTheme.typography.bodyMedium, color = Bone)
                        Switch(
                            checked = discoverable,
                            onCheckedChange = { discoverable = it },
                            colors = SwitchDefaults.colors(checkedThumbColor = AquaInk, checkedTrackColor = Aqua),
                            modifier = Modifier.testTag("networking_discoverable_switch"),
                        )
                    }
                    Button(
                        onClick = {
                            onSavePublicProfile(
                                publicProfile.copy(
                                    publicDisplayName = displayName,
                                    headline = headline,
                                    servicesOffered = splitCsv(servicesText),
                                    skills = splitCsv(skillsText),
                                    knowledgeAreas = splitCsv(knowledgeText),
                                    zoneOrCity = zone,
                                    availability = availability,
                                    bio = bio,
                                    discoverableInCircle = discoverable,
                                ),
                                discoverable,
                            )
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = AquaInk),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("networking_save_public_button"),
                    ) {
                        Text("Guardar y anunciar al círculo")
                    }
                    }
                }
            }
        }

        item(key = "private_card") {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = StageMid,
                border = BorderStroke(1.dp, CopperHot.copy(alpha = 0.45f)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(imageVector = Icons.Filled.Lock, contentDescription = null, tint = CopperHot, modifier = Modifier.size(18.dp))
                        Text(
                            text = "Contacto privado (solo local)",
                            style = MaterialTheme.typography.titleSmall,
                            color = Bone,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        text = stringResource(R.string.networking_privacy_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                    OutlinedTextField(
                        value = phone,
                        onValueChange = { phone = it },
                        label = { Text("Teléfono") },
                        singleLine = true,
                        colors = networkingFieldColors(),
                        modifier = Modifier.fillMaxWidth().testTag("networking_private_phone"),
                    )
                    OutlinedTextField(
                        value = whatsapp,
                        onValueChange = { whatsapp = it },
                        label = { Text("WhatsApp") },
                        singleLine = true,
                        colors = networkingFieldColors(),
                        modifier = Modifier.fillMaxWidth().testTag("networking_private_whatsapp"),
                    )
                    OutlinedTextField(
                        value = email,
                        onValueChange = { email = it },
                        label = { Text("Correo electrónico") },
                        singleLine = true,
                        colors = networkingFieldColors(),
                        modifier = Modifier.fillMaxWidth().testTag("networking_private_email"),
                    )
                    OutlinedTextField(
                        value = channel,
                        onValueChange = { channel = it },
                        label = { Text("Canal preferido") },
                        singleLine = true,
                        colors = networkingFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it },
                        label = { Text("Nota (ej. horario para llamar)") },
                        singleLine = true,
                        colors = networkingFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = {
                            onSavePrivateContact(
                                UserPrivateContactInfo(
                                    phone = phone,
                                    whatsapp = whatsapp,
                                    email = email,
                                    preferredChannel = channel,
                                    extraNote = note,
                                ),
                            )
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = CopperHot, contentColor = CopperInk),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("networking_save_private_button"),
                    ) {
                        Text("Guardar contacto privado")
                    }
                }
            }
        }
    }
}

@Composable
private fun NetworkingUserContactsTab(
    userContacts: List<AuthorizedUserContact>,
    onRemoveContact: (String) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "user_contacts_note") {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Aqua.copy(alpha = 0.10f),
                border = BorderStroke(1.dp, Aqua.copy(alpha = 0.35f)),
            ) {
                Text(
                    text = "Estos son tus contactos humanos autorizados (separados de los MURs del Enjambre). Solo aparecen aquí cuando la otra persona autorizó compartir sus datos.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Bone.copy(alpha = 0.9f),
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        if (userContacts.isEmpty()) {
            item(key = "user_contacts_empty") {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, Line),
                ) {
                    Text(
                        text = "Aún no tienes contactos personales recibidos por Networking. Los pares del Enjambre son MURs, no contactos tuyos.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        } else {
            items(userContacts, key = { it.id }) { item ->
                val formatted = item.contact.formattedForUser()
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, Aqua.copy(alpha = 0.45f)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = Bone,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                if (item.headline.isNotBlank()) {
                                    Text(text = item.headline, style = MaterialTheme.typography.bodySmall, color = Aqua)
                                }
                            }
                            IconButton(
                                onClick = { onRemoveContact(item.id) },
                                modifier = Modifier.testTag("networking_remove_user_contact_${item.id}"),
                            ) {
                                Icon(imageVector = Icons.Filled.DeleteOutline, contentDescription = "Quitar contacto del usuario", tint = Muted)
                            }
                        }
                        if (item.sourceMurName.isNotBlank() || item.reasonOrNeed.isNotBlank()) {
                            val originMeta = buildList {
                                if (item.sourceMurName.isNotBlank()) add("Autorizado vía MUR: ${item.sourceMurName}")
                                if (item.reasonOrNeed.isNotBlank()) add("Por: ${item.reasonOrNeed}")
                            }.joinToString(" · ")
                            Text(text = originMeta, style = MaterialTheme.typography.labelSmall, color = Muted)
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Ink2,
                            border = BorderStroke(1.dp, Line),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = formatted,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Bone,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(
                                    onClick = { clipboard.setText(AnnotatedString(formatted)) },
                                    modifier = Modifier.testTag("networking_copy_user_contact_${item.id}"),
                                ) {
                                    Icon(imageVector = Icons.Filled.ContentCopy, contentDescription = "Copiar contacto", tint = Aqua)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NetworkingCircleTab(
    peerProfiles: List<UserPublicNetworkingProfile>,
    onSearchService: (String) -> Unit,
) {
    var filter by remember { mutableStateOf("") }
    val filtered = remember(peerProfiles, filter) {
        if (filter.isBlank()) peerProfiles
        else peerProfiles.filter { UserNetworkingMatcher.scoreMatch(filter, it) != null || it.searchableText().contains(filter, ignoreCase = true) }
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "murs_disclaimer") {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Copper.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, CopperHot.copy(alpha = 0.4f)),
            ) {
                Text(
                    text = "Estos perfiles públicos llegan desde otros MURs del Enjambre (intermediarios). NO son contactos del usuario hasta que tú lo solicites y la otra persona autorice.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Bone.copy(alpha = 0.9f),
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        item(key = "circle_filter") {
            OutlinedTextField(
                value = filter,
                onValueChange = { filter = it },
                placeholder = { Text("Filtrar perfiles anunciados por MURs…", color = Muted) },
                leadingIcon = { Icon(imageVector = Icons.Filled.Search, contentDescription = null, tint = Aqua) },
                singleLine = true,
                colors = networkingFieldColors(),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().testTag("networking_circle_filter"),
            )
        }

        if (filtered.isEmpty()) {
            item(key = "circle_empty") {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, Line),
                ) {
                    Text(
                        text = if (peerProfiles.isEmpty()) {
                            "Aún no hay perfiles públicos laborales anunciados por otros MURs del Enjambre."
                        } else {
                            "Ningún perfil coincide con \"$filter\"."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        } else {
            items(filtered, key = { it.peerId }) { prof ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, Line),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = prof.publicDisplayName.ifBlank { "Usuario (perfil público)" },
                            style = MaterialTheme.typography.titleSmall,
                            color = Bone,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Intermediario MUR: ${prof.murName.ifBlank { "Enjambre" }}",
                            style = MaterialTheme.typography.labelSmall,
                            color = CopperHot,
                        )
                        if (prof.headline.isNotBlank()) {
                            Text(text = prof.headline, style = MaterialTheme.typography.bodySmall, color = Aqua)
                        }
                        if (prof.servicesOffered.isNotEmpty()) {
                            Text(
                                text = "Servicios: ${prof.servicesOffered.joinToString(", ")}",
                                style = MaterialTheme.typography.bodySmall,
                                color = Bone.copy(alpha = 0.85f),
                            )
                        }
                        if (prof.skills.isNotEmpty() || prof.knowledgeAreas.isNotEmpty()) {
                            Text(
                                text = (prof.skills + prof.knowledgeAreas).distinct().joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                        }
                        if (prof.zoneOrCity.isNotBlank() || prof.availability.isNotBlank()) {
                            Text(
                                text = listOf(prof.zoneOrCity, prof.availability).filter { it.isNotBlank() }.joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        OutlinedButton(
                            onClick = { onSearchService(prof.headline.ifBlank { prof.servicesOffered.firstOrNull().orEmpty() }.ifBlank { prof.publicDisplayName }) },
                            border = BorderStroke(1.dp, Aqua.copy(alpha = 0.6f)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Pedir contacto a su MUR", color = Aqua)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NetworkingBulletinBoardView(
    posts: List<CircleBulletinPost>,
    replies: List<BoardReply>,
    profileConfigured: Boolean,
    onlineMurPeersCount: Int,
    onPublishPost: (BulletinKind, String, String) -> Unit,
    onPublishJobSearchFromProfile: () -> Unit,
    onSyncBoard: () -> Unit,
    onRemovePost: (String) -> Unit,
    onRequestContactForReply: (CircleBulletinPost, BoardReply) -> Unit,
    onRequestContactForPost: (CircleBulletinPost) -> Unit,
) {
    var composeKind by remember { mutableStateOf(BulletinKind.SEEKING_WORK) }
    var title by remember { mutableStateOf("") }
    var summary by remember { mutableStateOf("") }
    val activePosts = remember(posts) { posts.filterNot { it.isExpired() } }
    val repliesByPost = remember(replies) { replies.groupBy { it.postId } }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("networking_bulletin_board"),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "board_channel_banner") {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = StageMid,
                border = BorderStroke(1.dp, Aqua.copy(alpha = 0.45f)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Tablón público del círculo",
                                style = MaterialTheme.typography.titleSmall,
                                color = Bone,
                            )
                            Text(
                                text = "$onlineMurPeersCount MUR(s) aprobado(s) en línea ahora · distinto de búsqueda web",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (onlineMurPeersCount > 0) Aqua else CopperHot,
                            )
                        }
                        OutlinedButton(
                            onClick = onSyncBoard,
                            border = BorderStroke(1.dp, Aqua.copy(alpha = 0.65f)),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("networking_board_sync_button"),
                        ) {
                            Text("Sincronizar", color = Aqua, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Text(
                        text = "Solo viaja por el Enjambre (sin teléfono, WhatsApp ni correo). Cada anuncio vence en 7 días y se sincroniza al conectar.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                }
            }
        }

        item(key = "board_compose_card") {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = StageMid,
                border = BorderStroke(1.dp, Line),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Publicar en el Tablón",
                        style = MaterialTheme.typography.titleSmall,
                        color = Bone,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        BulletinKind.entries.forEach { k ->
                            FilterChip(
                                selected = composeKind == k,
                                onClick = { composeKind = k },
                                label = { Text(k.labelEs, maxLines = 1) },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = Ink2,
                                    labelColor = Muted,
                                    selectedContainerColor = Aqua.copy(alpha = 0.22f),
                                    selectedLabelColor = Aqua,
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = composeKind == k,
                                    borderColor = Line,
                                    selectedBorderColor = Aqua.copy(alpha = 0.6f),
                                ),
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                    }
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Título breve") },
                        placeholder = { Text("Ej. Busco proyectos Kotlin / Android") },
                        singleLine = true,
                        colors = networkingFieldColors(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("networking_board_title_input"),
                    )
                    OutlinedTextField(
                        value = summary,
                        onValueChange = { summary = it },
                        label = { Text("Detalles públicos (sin contacto privado)") },
                        minLines = 2,
                        maxLines = 3,
                        colors = networkingFieldColors(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("networking_board_summary_input"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = {
                                val t = title.trim()
                                if (t.isNotEmpty()) {
                                    onPublishPost(composeKind, t, summary.trim())
                                    title = ""
                                    summary = ""
                                }
                            },
                            enabled = title.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(containerColor = Aqua, contentColor = AquaInk),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("networking_board_publish_button"),
                        ) {
                            Text("Publicar", maxLines = 1)
                        }
                        if (profileConfigured) {
                            OutlinedButton(
                                onClick = onPublishJobSearchFromProfile,
                                border = BorderStroke(1.dp, CopperHot.copy(alpha = 0.7f)),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("networking_board_from_profile_button"),
                            ) {
                                Text(
                                    text = "Con mi perfil",
                                    color = CopperHot,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (activePosts.isEmpty()) {
            item(key = "board_empty") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = StageMid.copy(alpha = 0.6f),
                    border = BorderStroke(1.dp, Line),
                ) {
                    Text(
                        text = "No hay anuncios activos todavía. Cuando publiques uno, verás también el registro exacto en el buzón del Enjambre con hora y envío real.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        } else {
            items(activePosts, key = { it.id }) { post ->
                val postReplies = repliesByPost[post.id].orEmpty()
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = StageMid,
                    border = BorderStroke(1.dp, if (post.isMine) Aqua.copy(alpha = 0.5f) else Line),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f),
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (post.isMine) Aqua.copy(alpha = 0.2f) else Copper.copy(alpha = 0.25f),
                                ) {
                                    Text(
                                        text = if (post.isMine) "Mío" else "Vía ${post.authorMurName}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (post.isMine) Aqua else CopperHot,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = Ink2,
                                ) {
                                    Text(
                                        text = post.kind.labelEs,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Bone,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            }
                            Text(
                                text = "Vence en ${post.remainingDays()} d",
                                style = MaterialTheme.typography.labelSmall,
                                color = Muted,
                            )
                        }
                        Text(
                            text = post.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = Bone,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (post.summary.isNotBlank()) {
                            Text(
                                text = post.summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = Muted,
                            )
                        }
                        if (post.tags.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                post.tags.take(6).forEach { tag ->
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = Ink2,
                                        border = BorderStroke(1.dp, Line),
                                    ) {
                                        Text(
                                            text = tag,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Muted,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                        }
                        Text(
                            text = if (post.isMine) {
                                "Enviado a ${post.deliveredToPeers} MUR(s) en línea · se sincroniza al conectar"
                            } else {
                                "Publicado por ${post.authorPublicName}${if (post.zoneOrCity.isNotBlank()) " · ${post.zoneOrCity}" else ""}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (post.isMine && post.deliveredToPeers == 0) CopperHot else Aqua,
                        )
                        if (postReplies.isNotEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "Coincidencias (${postReplies.size}):",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Aqua,
                                )
                                postReplies.forEach { rep ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = Ink2,
                                        border = BorderStroke(1.dp, Aqua.copy(alpha = 0.35f)),
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(10.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = "${rep.fromPublicName} (vía ${rep.fromMurName})",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Bone,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            Text(
                                                text = rep.message,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = Muted,
                                            )
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.End,
                                            ) {
                                                OutlinedButton(
                                                    onClick = { onRequestContactForReply(post, rep) },
                                                    border = BorderStroke(1.dp, Aqua.copy(alpha = 0.7f)),
                                                    shape = RoundedCornerShape(10.dp),
                                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                                    modifier = Modifier
                                                        .heightIn(min = 48.dp)
                                                        .testTag("networking_board_reply_contact_${rep.id}"),
                                                ) {
                                                    Text(
                                                        text = "Pedir contacto",
                                                        color = Aqua,
                                                        style = MaterialTheme.typography.labelMedium,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            if (post.isMine) {
                                OutlinedButton(
                                    onClick = { onRemovePost(post.id) },
                                    border = BorderStroke(1.dp, Danger.copy(alpha = 0.6f)),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text("Eliminar", color = Danger)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { onRequestContactForPost(post) },
                                    border = BorderStroke(1.dp, Aqua.copy(alpha = 0.65f)),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text("Pedir contacto a su MUR", color = Aqua)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun splitCsv(raw: String): List<String> =
    raw.split(",", ";", "\n").map { it.trim() }.filter { it.isNotEmpty() }.distinct()

@Composable
private fun networkingFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Aqua,
    unfocusedBorderColor = Line,
    focusedTextColor = Bone,
    unfocusedTextColor = Bone,
    focusedLabelColor = Aqua,
    unfocusedLabelColor = Muted,
    cursorColor = Aqua,
)
