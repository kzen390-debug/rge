package com.rge.aistudio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.rge.ai.policy.AiMessageRole
import com.rge.ai.policy.AiProviderKind
import com.rge.aistudio.agent.ProjectCheckpointSummary
import com.rge.aistudio.agent.StagedChangeSet
import com.rge.aistudio.agent.StagedOpKind
import com.rge.aistudio.data.AiMessageEntity
import com.rge.aistudio.testing.VerificationBadge

private object StudioColors {
    val BgCanvas = Color(0xFF0B0F17)
    val BgSurface = Color(0xFF111827)
    val BgCard = Color(0xFF161F30)
    val BgCardElevated = Color(0xFF1C273B)
    val BgSelected = Color(0xFF122B40)
    val BorderSubtle = Color(0xFF1E293B)
    val BorderMuted = Color(0xFF283548)
    val AccentCyan = Color(0xFF0EA5E9)
    val AccentCyanBright = Color(0xFF38BDF8)
    val AccentCyanMuted = Color(0xFF0C4A6E)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)
    val Danger = Color(0xFFEF4444)
    val DangerBright = Color(0xFFF87171)
    val AmberBright = Color(0xFFFBBF24)
}

/**
 * Full-screen / overlay conversational AI Studio UI for RGE.
 * Enforces strict zero-cost model visibility, transparent quota status, mode selection,
 * explicit cloud privacy consent, staged diff approval, 1-tap pre-change checkpoint rollback,
 * and 7-state evidence-backed deterministic test / bounded self-repair controls.
 */
@Composable
fun AiStudioSheet(
    controller: AiStudioController,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by controller.uiState.collectAsState()
    var promptText by remember { mutableStateOf("") }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showCheckpointsDialog by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.lastIndex)
        }
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = StudioColors.BgCanvas,
        contentColor = StudioColors.TextPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(StudioColors.BgSurface)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "RGE AI Studio",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = StudioColors.TextPrimary,
                        )
                        Text(
                            text = "✦",
                            fontSize = 13.sp,
                            color = StudioColors.AccentCyanBright,
                        )
                    }
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = state.projectName,
                        fontSize = 11.sp,
                        color = StudioColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .background(StudioColors.BgCard, RoundedCornerShape(6.dp))
                            .border(1.dp, StudioColors.BorderSubtle, RoundedCornerShape(6.dp))
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (state.checkpoints.isNotEmpty()) {
                        StudioHeaderChip(
                            text = "Undo (${state.checkpoints.size})",
                            textColor = StudioColors.AmberBright,
                            onClick = { showCheckpointsDialog = true },
                        )
                    }
                    StudioHeaderChip(
                        text = "Providers",
                        textColor = StudioColors.TextPrimary,
                        onClick = { showSettingsDialog = true },
                    )
                    StudioHeaderChip(
                        text = "Clear",
                        textColor = StudioColors.TextSecondary,
                        onClick = { controller.clearConversation() },
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(StudioColors.BgCard)
                            .border(1.dp, StudioColors.BorderMuted, RoundedCornerShape(8.dp))
                            .clickable(onClick = onClose),
                    ) {
                        Text(
                            text = "✕",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = StudioColors.TextPrimary,
                        )
                    }
                }
            }

            // Full-width segmented mode selector (Ask | Plan | Build) — never clips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(StudioColors.BgSurface)
                    .border(1.dp, StudioColors.BorderSubtle, RoundedCornerShape(10.dp))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (mode in AiStudioMode.entries) {
                    val selected = state.mode == mode
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (selected) StudioColors.BgSelected else Color.Transparent)
                            .then(
                                if (selected) {
                                    Modifier.border(1.dp, StudioColors.AccentCyan.copy(alpha = 0.6f), RoundedCornerShape(7.dp))
                                } else {
                                    Modifier
                                },
                            )
                            .clickable { controller.setMode(mode) }
                            .padding(vertical = 7.dp),
                    ) {
                        Text(
                            text = mode.displayName,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) StudioColors.AccentCyanBright else StudioColors.TextSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }

            // Unified Model + Verification Evidence Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(StudioColors.BgSurface)
                    .border(1.dp, StudioColors.BorderSubtle, RoundedCornerShape(10.dp)),
            ) {
                // Active model & quota strip
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    val modelLabel = state.selectedModelId.ifBlank {
                        if (state.isLoadingModels) "Loading verified free models..." else "No model selected"
                    }
                    val quotaLabel = when (state.activeProvider) {
                        AiProviderKind.OLLAMA_LOCAL -> "Ollama LAN • Unmetered"
                        AiProviderKind.OPENCODE_ZEN -> "OpenCode Zen • Verified Free"
                        AiProviderKind.OPENROUTER_FREE -> {
                            val rpm = state.quota?.requestsPerMinuteLimit ?: 20
                            val rpd = state.quota?.requestsPerDayLimit ?: 50
                            "OpenRouter Free • $rpm RPM / $rpd RPD"
                        }
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { showSettingsDialog = true },
                    ) {
                        Text(
                            text = modelLabel,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = StudioColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = quotaLabel,
                            fontSize = 10.sp,
                            color = StudioColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    StudioHeaderChip(
                        text = "Refresh ›",
                        textColor = StudioColors.AccentCyanBright,
                        onClick = { controller.refreshCatalogAndQuota(forceRefresh = true) },
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(StudioColors.BorderSubtle),
                )

                // 7-State Evidence-Backed Verification & Self-Repair Bar
                VerificationEvidenceBar(
                    state = state,
                    onRunTests = { controller.runDeterministicTests() },
                    onStartRepair = { controller.startBoundedSelfRepair(autoApplyNonDestructive = false) },
                )
            }

            state.errorMessage?.let { err ->
                Text(
                    text = err,
                    color = Color(0xFFFCA5A5),
                    fontSize = 11.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF450A0A))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }

            state.statusMessage?.let { info ->
                Text(
                    text = info,
                    color = Color(0xFFBAE6FD),
                    fontSize = 11.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(StudioColors.AccentCyanMuted)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }

            // Chat transcript
            if (state.messages.isEmpty()) {
                EmptyStudioPromptStarters(
                    mode = state.mode,
                    onPickStarter = { starter ->
                        promptText = ""
                        controller.sendPrompt(starter)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.messages, key = { it.id }) { msg ->
                        ChatMessageBubble(message = msg)
                    }
                }
            }

            // Staged Diff Approval Card (Build Mode / Self-Repair)
            state.pendingChangeSet?.let { changeSet ->
                StagedDiffApprovalCard(
                    changeSet = changeSet,
                    onApprove = { controller.approvePendingChanges(confirmDestructive = false) },
                    onReject = { controller.rejectPendingChanges() },
                )
            }

            // Composer bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(StudioColors.BgCanvas)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = promptText,
                    onValueChange = { promptText = it },
                    placeholder = {
                        Text(
                            "Ask RGE AI Studio (${state.mode.displayName})...",
                            fontSize = 13.sp,
                            color = StudioColors.TextMuted,
                        )
                    },
                    shape = RoundedCornerShape(22.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = StudioColors.BgSurface,
                        unfocusedContainerColor = StudioColors.BgSurface,
                        focusedBorderColor = StudioColors.AccentCyan,
                        unfocusedBorderColor = StudioColors.BorderMuted,
                        focusedTextColor = StudioColors.TextPrimary,
                        unfocusedTextColor = StudioColors.TextPrimary,
                    ),
                    modifier = Modifier.weight(1f),
                    maxLines = 4,
                    enabled = !state.isStreaming && !state.isRepairing,
                )
                Spacer(modifier = Modifier.width(8.dp))
                if (state.isStreaming) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .height(42.dp)
                            .clip(CircleShape)
                            .background(StudioColors.Danger)
                            .clickable { controller.cancelStreaming() }
                            .padding(horizontal = 14.dp),
                    ) {
                        Text("Stop", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    val canSend = promptText.isNotBlank() && !state.isRepairing
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(if (canSend) StudioColors.AccentCyan else StudioColors.BgCardElevated)
                            .clickable(enabled = canSend) {
                                val toSend = promptText
                                promptText = ""
                                controller.sendPrompt(toSend)
                            },
                    ) {
                        Text(
                            text = "➤",
                            color = if (canSend) Color.White else StudioColors.TextMuted,
                            fontSize = 16.sp,
                        )
                    }
                }
            }
        }
    }

    if (showSettingsDialog) {
        ProviderSettingsDialog(
            state = state,
            onSwitchProvider = { controller.switchProvider(it) },
            onSelectModel = { controller.selectModel(it) },
            onSaveOpenRouterKey = { controller.saveOpenRouterKey(it) },
            onSaveOpenCodeKey = { controller.saveOpenCodeKey(it) },
            onSaveOllamaUrl = { controller.saveOllamaUrl(it) },
            onSearchHf = { controller.searchHuggingFaceModels(it) },
            onSelectHfRepo = { controller.selectHuggingFaceRepo(it) },
            onDownloadHfFile = { repo, file -> controller.downloadHuggingFaceFile(repo, file) },
            onCancelHfDownload = { controller.cancelHuggingFaceDownload() },
            onDeleteLocalModel = { controller.deleteDownloadedLocalModel(it) },
            onDismiss = { showSettingsDialog = false },
        )
    }

    if (showCheckpointsDialog) {
        CheckpointsRollbackDialog(
            checkpoints = state.checkpoints,
            onRollback = { cpId ->
                showCheckpointsDialog = false
                controller.rollbackToCheckpoint(cpId)
            },
            onDismiss = { showCheckpointsDialog = false },
        )
    }

    if (state.showDestructiveConfirmDialog) {
        DestructiveActionConfirmDialog(
            targets = state.destructiveTargets,
            onConfirm = { controller.approvePendingChanges(confirmDestructive = true) },
            onDismiss = { controller.dismissDestructiveConfirmDialog() },
        )
    }

    if (state.showPrivacyConsentDialog) {
        CloudPrivacyConsentDialog(
            onAcceptCloud = { controller.grantCloudPrivacyConsentAndResume() },
            onSwitchToOllama = {
                controller.dismissPrivacyConsentDialog()
                controller.switchProvider(AiProviderKind.OLLAMA_LOCAL)
            },
            onDismiss = { controller.dismissPrivacyConsentDialog() },
        )
    }
}

@Composable
private fun StudioHeaderChip(
    text: String,
    textColor: Color,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(StudioColors.BgCard)
            .border(1.dp, StudioColors.BorderMuted, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = textColor,
            maxLines = 1,
        )
    }
}

@Composable
private fun VerificationEvidenceBar(
    state: AiStudioUiState,
    onRunTests: () -> Unit,
    onStartRepair: () -> Unit,
) {
    val ev = state.verificationEvidence
    val badgeBg = when (ev.badge) {
        VerificationBadge.TEST_PASSED, VerificationBadge.COMPILED_SUCCESSFULLY, VerificationBadge.VALIDATED_SUCCESSFULLY ->
            Color(0xFF14532D)
        VerificationBadge.PARTIALLY_PASSED, VerificationBadge.RUNTIME_STARTED ->
            Color(0xFF422006)
        VerificationBadge.FAILED ->
            Color(0xFF450A0A)
        VerificationBadge.NOT_TESTED ->
            StudioColors.BgCardElevated
    }
    val badgeFg = when (ev.badge) {
        VerificationBadge.TEST_PASSED, VerificationBadge.COMPILED_SUCCESSFULLY, VerificationBadge.VALIDATED_SUCCESSFULLY ->
            Color(0xFF86EFAC)
        VerificationBadge.PARTIALLY_PASSED, VerificationBadge.RUNTIME_STARTED ->
            Color(0xFFFDE047)
        VerificationBadge.FAILED ->
            Color(0xFFFCA5A5)
        VerificationBadge.NOT_TESTED ->
            StudioColors.TextSecondary
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = ev.badge.label,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = badgeFg,
                modifier = Modifier
                    .background(badgeBg, RoundedCornerShape(6.dp))
                    .padding(horizontal = 7.dp, vertical = 3.dp),
            )
            Text(
                text = if (state.isRepairing) {
                    "Repairing (${state.repairAttempt}/3 • ${state.repairToolCallsUsed}/20)..."
                } else {
                    ev.summary
                },
                fontSize = 11.sp,
                color = StudioColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.width(6.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (ev.canAutoRepair) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF422006))
                        .border(1.dp, StudioColors.AmberBright.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                        .clickable(enabled = !state.isRepairing && !state.isStreaming, onClick = onStartRepair)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Text("Repair (3x)", color = StudioColors.AmberBright, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(StudioColors.AccentCyan)
                    .clickable(enabled = !state.isRunningTests && !state.isRepairing, onClick = onRunTests)
                    .padding(horizontal = 11.dp, vertical = 5.dp),
            ) {
                Text(
                    text = if (state.isRunningTests) "Running..." else "Run Tests",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun StagedDiffApprovalCard(
    changeSet: StagedChangeSet,
    onApprove: () -> Unit,
    onReject: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(StudioColors.BgSurface)
            .border(1.dp, StudioColors.AccentCyan.copy(alpha = 0.45f))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Staged Diff Review (${changeSet.operations.size} change${if (changeSet.operations.size == 1) "" else "s"})",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
            Text(
                text = if (changeSet.hasDestructiveOperations) "INCLUDES DELETE" else "AUTO-CHECKPOINT",
                fontSize = 10.sp,
                color = if (changeSet.hasDestructiveOperations) Color(0xFFFCA5A5) else StudioColors.AccentCyanBright,
                fontWeight = FontWeight.SemiBold,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 180.dp)
                .verticalScroll(rememberScrollState())
                .background(StudioColors.BgCanvas, RoundedCornerShape(8.dp))
                .border(1.dp, StudioColors.BorderSubtle, RoundedCornerShape(8.dp))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (op in changeSet.operations) {
                val badgeColor = when (op.kind) {
                    StagedOpKind.CREATE -> Color(0xFF4ADE80)
                    StagedOpKind.UPDATE -> StudioColors.AccentCyanBright
                    StagedOpKind.DELETE -> StudioColors.DangerBright
                }
                Text(
                    text = "[${op.kind.badge}] ${op.summary}",
                    fontSize = 11.sp,
                    color = badgeColor,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = op.diffPreview,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = StudioColors.TextPrimary,
                )
                HorizontalDivider(color = StudioColors.BorderSubtle)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onReject,
                modifier = Modifier.weight(1f),
            ) {
                Text("Reject")
            }
            Button(
                onClick = onApprove,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (changeSet.hasDestructiveOperations) Color(0xFFB91C1C) else StudioColors.AccentCyan,
                ),
            ) {
                Text(if (changeSet.hasDestructiveOperations) "Review Delete..." else "Approve & Apply")
            }
        }
    }
}

@Composable
private fun CheckpointsRollbackDialog(
    checkpoints: List<ProjectCheckpointSummary>,
    onRollback: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pre-Change Checkpoints") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Every approved AI edit saves a full .rge snapshot before modifying your scene. Tap Rollback to restore instantly.",
                    style = MaterialTheme.typography.bodySmall,
                )
                for (cp in checkpoints) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(StudioColors.BgCard, RoundedCornerShape(8.dp))
                            .padding(8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = cp.label,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${cp.id} • #${cp.sha256Short} • ${cp.byteSize / 1024} KB",
                                style = MaterialTheme.typography.labelSmall,
                                color = StudioColors.TextSecondary,
                            )
                        }
                        TextButton(onClick = { onRollback(cp.id) }) {
                            Text("Rollback", color = StudioColors.AmberBright)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

@Composable
private fun DestructiveActionConfirmDialog(
    targets: List<String>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Confirm Destructive Action") },
        text = {
            Text(
                "This staged patch will delete: ${targets.joinToString(", ")}. A pre-change .rge checkpoint will be saved automatically before applying.",
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB91C1C)),
            ) {
                Text("Confirm Delete & Apply")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun EmptyStudioPromptStarters(
    mode: AiStudioMode,
    onPickStarter: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val starters = listOf(
        "Explain the entities and Rhai scripts in my active scene." to "Analyze entity hierarchy & active scripts",
        "Plan a collectible coin pickup with a sensor trigger and sound effect." to "Design logical flow, events & collision",
        "Check my script logs and suggest a deterministic .rgetest.json test." to "Generate JSON test suite for validation",
    )
    Column(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = "${mode.displayName} Mode — ${mode.permissionBadge}",
            fontSize = 15.sp,
            color = StudioColors.TextPrimary,
            fontWeight = FontWeight.Bold,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = mode.description,
            fontSize = 12.sp,
            color = StudioColors.TextSecondary,
        )
        Spacer(modifier = Modifier.height(14.dp))
        for ((prompt, subtitle) in starters) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(StudioColors.BgSurface)
                    .border(1.dp, StudioColors.BorderSubtle, RoundedCornerShape(10.dp))
                    .clickable { onPickStarter(prompt) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = prompt,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = StudioColors.TextPrimary,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        fontSize = 10.sp,
                        color = StudioColors.TextSecondary,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "›",
                    fontSize = 18.sp,
                    color = StudioColors.TextMuted,
                )
            }
        }
    }
}

@Composable
private fun ChatMessageBubble(message: AiMessageEntity) {
    val isUser = message.role == AiMessageRole.USER.name
    val bgColor = when {
        message.isError -> Color(0xFF450A0A)
        isUser -> StudioColors.AccentCyanMuted
        else -> StudioColors.BgSurface
    }
    val borderColor = when {
        message.isError -> StudioColors.Danger.copy(alpha = 0.5f)
        isUser -> StudioColors.AccentCyan.copy(alpha = 0.45f)
        else -> StudioColors.BorderSubtle
    }
    val alignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart

    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = alignment) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .clip(RoundedCornerShape(12.dp))
                .background(bgColor)
                .border(1.dp, borderColor, RoundedCornerShape(12.dp))
                .padding(11.dp),
        ) {
            Text(
                text = if (isUser) "You" else "RGE AI",
                fontSize = 10.sp,
                color = if (isUser) StudioColors.AccentCyanBright else StudioColors.TextSecondary,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = message.content.ifEmpty { "..." },
                fontSize = 13.sp,
                color = StudioColors.TextPrimary,
            )
        }
    }
}

@Composable
private fun ProviderSettingsDialog(
    state: AiStudioUiState,
    onSwitchProvider: (AiProviderKind) -> Unit,
    onSelectModel: (String) -> Unit,
    onSaveOpenRouterKey: (String) -> Unit,
    onSaveOpenCodeKey: (String) -> Unit,
    onSaveOllamaUrl: (String) -> Unit,
    onSearchHf: (String) -> Unit,
    onSelectHfRepo: (String) -> Unit,
    onDownloadHfFile: (String, String) -> Unit,
    onCancelHfDownload: () -> Unit,
    onDeleteLocalModel: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var activeSection by remember { mutableStateOf(0) } // 0 = Providers & Models, 1 = Hugging Face GGUF
    var openRouterKeyInput by remember { mutableStateOf("") }
    var openCodeKeyInput by remember { mutableStateOf("") }
    var ollamaInput by remember(state.ollamaBaseUrl) { mutableStateOf(state.ollamaBaseUrl) }
    var hfSearchInput by remember(state.hfQuery) { mutableStateOf(state.hfQuery) }

    LaunchedEffect(activeSection) {
        if (activeSection == 1 && state.hfResults.isEmpty() && !state.hfIsSearching) {
            onSearchHf(hfSearchInput)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 640.dp),
            shape = RoundedCornerShape(14.dp),
            color = StudioColors.BgSurface,
            contentColor = StudioColors.TextPrimary,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, StudioColors.BorderMuted, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "AI Providers & Local Models",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = StudioColors.TextPrimary,
                    )
                    StudioHeaderChip(
                        text = "Done",
                        textColor = StudioColors.AccentCyanBright,
                        onClick = onDismiss,
                    )
                }

                // Section Switcher: Providers & Models | Hugging Face GGUF
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(9.dp))
                        .background(StudioColors.BgCanvas)
                        .border(1.dp, StudioColors.BorderSubtle, RoundedCornerShape(9.dp))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf("Providers & Models", "Hugging Face GGUF").forEachIndexed { idx, label ->
                        val selected = activeSection == idx
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(7.dp))
                                .background(if (selected) StudioColors.BgSelected else Color.Transparent)
                                .clickable { activeSection = idx }
                                .padding(vertical = 7.dp),
                        ) {
                            Text(
                                text = label,
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) StudioColors.AccentCyanBright else StudioColors.TextSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                }

                if (activeSection == 0) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = state.activeProvider == AiProviderKind.OPENROUTER_FREE,
                                onClick = { onSwitchProvider(AiProviderKind.OPENROUTER_FREE) },
                                label = { Text("OpenRouter Free", fontSize = 11.sp) },
                            )
                            FilterChip(
                                selected = state.activeProvider == AiProviderKind.OPENCODE_ZEN,
                                onClick = { onSwitchProvider(AiProviderKind.OPENCODE_ZEN) },
                                label = { Text("OpenCode Zen", fontSize = 11.sp) },
                            )
                            FilterChip(
                                selected = state.activeProvider == AiProviderKind.OLLAMA_LOCAL,
                                onClick = { onSwitchProvider(AiProviderKind.OLLAMA_LOCAL) },
                                label = { Text("Local Ollama", fontSize = 11.sp) },
                            )
                        }

                        when (state.activeProvider) {
                            AiProviderKind.OPENROUTER_FREE -> {
                                Text(
                                    text = if (state.hasOpenRouterKey) {
                                        "OpenRouter Key: Encrypted in Android Keystore (Tink AES256-GCM)"
                                    } else {
                                        "OpenRouter Key: Not configured (free tier: 20 RPM / 50 RPD)"
                                    },
                                    fontSize = 11.sp,
                                    color = StudioColors.TextSecondary,
                                )
                                OutlinedTextField(
                                    value = openRouterKeyInput,
                                    onValueChange = { openRouterKeyInput = it },
                                    label = { Text("OpenRouter BYOK API Key", fontSize = 11.sp) },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = {
                                            onSaveOpenRouterKey(openRouterKeyInput)
                                            openRouterKeyInput = ""
                                        },
                                        enabled = openRouterKeyInput.isNotBlank(),
                                    ) {
                                        Text("Save Key")
                                    }
                                    if (state.hasOpenRouterKey) {
                                        OutlinedButton(onClick = { onSaveOpenRouterKey("") }) {
                                            Text("Clear Key")
                                        }
                                    }
                                }
                            }

                            AiProviderKind.OPENCODE_ZEN -> {
                                Text(
                                    text = if (state.hasOpenCodeKey) {
                                        "OpenCode Zen Key: Encrypted in Android Keystore"
                                    } else {
                                        "OpenCode Zen Free: Works out of the box (optional API key)"
                                    },
                                    fontSize = 11.sp,
                                    color = StudioColors.TextSecondary,
                                )
                                OutlinedTextField(
                                    value = openCodeKeyInput,
                                    onValueChange = { openCodeKeyInput = it },
                                    label = { Text("OpenCode Zen API Key (Optional)", fontSize = 11.sp) },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = {
                                            onSaveOpenCodeKey(openCodeKeyInput)
                                            openCodeKeyInput = ""
                                        },
                                        enabled = openCodeKeyInput.isNotBlank(),
                                    ) {
                                        Text("Save Key")
                                    }
                                    if (state.hasOpenCodeKey) {
                                        OutlinedButton(onClick = { onSaveOpenCodeKey("") }) {
                                            Text("Clear Key")
                                        }
                                    }
                                }
                            }

                            AiProviderKind.OLLAMA_LOCAL -> {
                                OutlinedTextField(
                                    value = ollamaInput,
                                    onValueChange = { ollamaInput = it },
                                    label = { Text("Ollama LAN URL (loopback / RFC 1918)", fontSize = 11.sp) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Button(onClick = { onSaveOllamaUrl(ollamaInput) }) {
                                    Text("Save Ollama URL")
                                }
                            }
                        }

                        HorizontalDivider(color = StudioColors.BorderSubtle)
                        Text(
                            text = "Verified Free Models (${state.availableModels.size})",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = StudioColors.TextPrimary,
                        )
                        if (state.isLoadingModels) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text("Fetching verified free catalog...", fontSize = 11.sp, color = StudioColors.TextSecondary)
                            }
                        } else if (state.availableModels.isEmpty()) {
                            Text(
                                text = "No verified free models found for this provider right now.",
                                fontSize = 11.sp,
                                color = StudioColors.TextMuted,
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                for (model in state.availableModels) {
                                    val selected = model.id == state.selectedModelId
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (selected) StudioColors.BgSelected else StudioColors.BgCard)
                                            .border(
                                                1.dp,
                                                if (selected) StudioColors.AccentCyan else StudioColors.BorderSubtle,
                                                RoundedCornerShape(8.dp),
                                            )
                                            .clickable { onSelectModel(model.id) }
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = model.name,
                                                fontSize = 12.sp,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                color = if (selected) StudioColors.AccentCyanBright else StudioColors.TextPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = "${model.id} • ${model.contextLength / 1024}k ctx" +
                                                    if (model.supportsTools) " • Tools" else "",
                                                fontSize = 10.sp,
                                                color = StudioColors.TextSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (selected) {
                                            Text("✓", color = StudioColors.AccentCyanBright, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // Hugging Face Local GGUF Browser & Downloader
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = hfSearchInput,
                                onValueChange = { hfSearchInput = it },
                                placeholder = { Text("Search GGUF (e.g. qwen, llama, gemma)", fontSize = 11.sp) },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = { onSearchHf(hfSearchInput) },
                                enabled = !state.hfIsSearching,
                            ) {
                                Text("Search", fontSize = 11.sp)
                            }
                        }

                        state.hfError?.let { err ->
                            Text(
                                text = err,
                                fontSize = 11.sp,
                                color = Color(0xFFFCA5A5),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFF450A0A))
                                    .padding(8.dp),
                            )
                        }

                        state.hfDownloadingFile?.let { file ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(StudioColors.BgCard)
                                    .border(1.dp, StudioColors.AccentCyan.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "Downloading $file",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = StudioColors.AccentCyanBright,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    StudioHeaderChip(
                                        text = "Cancel",
                                        textColor = StudioColors.DangerBright,
                                        onClick = onCancelHfDownload,
                                    )
                                }
                                LinearProgressIndicator(
                                    progress = { state.hfDownloadProgress },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                val dlMb = state.hfDownloadBytes / (1024f * 1024f)
                                val totMb = state.hfTotalBytes / (1024f * 1024f)
                                Text(
                                    text = if (state.hfTotalBytes > 0L) {
                                        String.format("%.1f / %.1f MB (%.0f%%)", dlMb, totMb, state.hfDownloadProgress * 100f)
                                    } else {
                                        String.format("%.1f MB downloaded", dlMb)
                                    },
                                    fontSize = 10.sp,
                                    color = StudioColors.TextSecondary,
                                )
                            }
                        }

                        if (state.downloadedLocalModels.isNotEmpty()) {
                            Text(
                                text = "Downloaded On-Device Models (${state.downloadedLocalModels.size})",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = StudioColors.TextPrimary,
                            )
                            for (local in state.downloadedLocalModels) {
                                val sizeMb = local.sizeBytes / (1024f * 1024f)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(StudioColors.BgCard)
                                        .border(1.dp, StudioColors.BorderSubtle, RoundedCornerShape(8.dp))
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = local.fileName,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = StudioColors.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = String.format("%.1f MB • Saved in models/", sizeMb),
                                            fontSize = 10.sp,
                                            color = StudioColors.TextMuted,
                                        )
                                    }
                                    StudioHeaderChip(
                                        text = "Delete",
                                        textColor = StudioColors.DangerBright,
                                        onClick = { onDeleteLocalModel(local.fileName) },
                                    )
                                }
                            }
                            HorizontalDivider(color = StudioColors.BorderSubtle)
                        }

                        Text(
                            text = "Hugging Face GGUF Catalog (${state.hfResults.size})",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = StudioColors.TextPrimary,
                        )

                        if (state.hfIsSearching) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text("Searching Hugging Face...", fontSize = 11.sp, color = StudioColors.TextSecondary)
                            }
                        } else {
                            for (repo in state.hfResults) {
                                val isSelected = state.hfSelectedRepoId == repo.id
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (isSelected) StudioColors.BgCardElevated else StudioColors.BgCard)
                                        .border(
                                            1.dp,
                                            if (isSelected) StudioColors.AccentCyan else StudioColors.BorderSubtle,
                                            RoundedCornerShape(8.dp),
                                        )
                                        .clickable { onSelectHfRepo(repo.id) }
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = repo.id,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = StudioColors.TextPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = "${repo.downloads} downloads • ${repo.likes} likes",
                                                fontSize = 10.sp,
                                                color = StudioColors.TextSecondary,
                                            )
                                        }
                                        Text(
                                            text = if (isSelected) "▼" else "›",
                                            fontSize = 14.sp,
                                            color = StudioColors.AccentCyanBright,
                                        )
                                    }

                                    if (isSelected) {
                                        if (state.hfIsLoadingFiles) {
                                            Text("Loading .gguf files...", fontSize = 10.sp, color = StudioColors.TextSecondary)
                                        } else if (state.hfFiles.isEmpty()) {
                                            Text("No .gguf files found in repo.", fontSize = 10.sp, color = StudioColors.TextMuted)
                                        } else {
                                            for (file in state.hfFiles) {
                                                val mb = file.sizeBytes / (1024f * 1024f)
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .background(StudioColors.BgSurface)
                                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Column(modifier = Modifier.weight(1f)) {
                                                        Text(
                                                            text = file.fileName,
                                                            fontSize = 11.sp,
                                                            color = StudioColors.TextPrimary,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                        Text(
                                                            text = if (file.sizeBytes > 0L) String.format("%.1f MB", mb) else "Size unknown",
                                                            fontSize = 10.sp,
                                                            color = StudioColors.TextMuted,
                                                        )
                                                    }
                                                    StudioHeaderChip(
                                                        text = "Download",
                                                        textColor = StudioColors.AccentCyanBright,
                                                        onClick = { onDownloadHfFile(repo.id, file.fileName) },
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
        }
    }
}

@Composable
private fun CloudPrivacyConsentDialog(
    onAcceptCloud: () -> Unit,
    onSwitchToOllama: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Cloud AI Privacy Notice") },
        text = {
            Text(
                "Sending a prompt to OpenRouter or OpenCode Zen transmits your prompt and a compact summary of the active scene, entities, and scripts to the selected verified-free model. API keys are encrypted in Android Keystore and never exported into .rge archives. You can also use Local Ollama completely offline on your LAN.",
            )
        },
        confirmButton = {
            Button(onClick = onAcceptCloud) {
                Text("Allow Free Cloud AI")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(
                    onClick = onSwitchToOllama,
                    colors = ButtonDefaults.textButtonColors(contentColor = StudioColors.AccentCyanBright),
                ) {
                    Text("Use Local Ollama")
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
            }
        },
    )
}
