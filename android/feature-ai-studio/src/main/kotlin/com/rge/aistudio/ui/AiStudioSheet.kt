package com.rge.aistudio.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rge.ai.policy.AiMessageRole
import com.rge.ai.policy.AiProviderKind
import com.rge.aistudio.data.AiMessageEntity

/**
 * Full-screen / overlay conversational AI Studio UI for RGE.
 * Enforces strict zero-cost model visibility, transparent quota status, mode selection,
 * and explicit cloud privacy consent before sending context to OpenRouter.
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
    val listState = rememberLazyListState()

    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.lastIndex)
        }
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = Color(0xFF0F172A),
        contentColor = Color(0xFFF8FAFC),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF1E293B))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "RGE AI Studio",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Text(
                        text = "${state.projectName} • Verified Free Only",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF38BDF8),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { showSettingsDialog = true }) {
                        Text("Providers", color = Color(0xFFCBD5E1))
                    }
                    TextButton(onClick = { controller.clearConversation() }) {
                        Text("Clear", color = Color(0xFF94A3B8))
                    }
                    TextButton(onClick = onClose) {
                        Text("Close", color = Color(0xFFF87171))
                    }
                }
            }

            // Mode selector chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (mode in AiStudioMode.entries) {
                    FilterChip(
                        selected = state.mode == mode,
                        onClick = { controller.setMode(mode) },
                        label = { Text("${mode.displayName} (${mode.permissionBadge})") },
                    )
                }
            }

            // Active model & quota strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF172033))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val modelLabel = state.selectedModelId.ifBlank {
                    if (state.isLoadingModels) "Loading verified free models..." else "No model selected"
                }
                val quotaLabel = when (state.activeProvider) {
                    AiProviderKind.OLLAMA_LOCAL -> "Ollama LAN • Unmetered"
                    AiProviderKind.OPENROUTER_FREE -> {
                        val rpm = state.quota?.requestsPerMinuteLimit ?: 20
                        val rpd = state.quota?.requestsPerDayLimit ?: 50
                        "OpenRouter Free • $rpm RPM / $rpd RPD"
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = modelLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color(0xFFE2E8F0),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = quotaLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF94A3B8),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(onClick = { controller.refreshCatalogAndQuota(forceRefresh = true) }) {
                    Text("Refresh", color = Color(0xFF38BDF8))
                }
            }

            state.errorMessage?.let { err ->
                Text(
                    text = err,
                    color = Color(0xFFFCA5A5),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF450A0A))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }

            state.statusMessage?.let { info ->
                Text(
                    text = info,
                    color = Color(0xFFBAE6FD),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF0C4A6E))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }

            HorizontalDivider(color = Color(0xFF334155))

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

            // Composer bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF1E293B))
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = promptText,
                    onValueChange = { promptText = it },
                    placeholder = { Text("Ask RGE AI Studio (${state.mode.displayName} mode)...") },
                    modifier = Modifier.weight(1f),
                    maxLines = 4,
                    enabled = !state.isStreaming,
                )
                Spacer(modifier = Modifier.width(8.dp))
                if (state.isStreaming) {
                    OutlinedButton(onClick = { controller.cancelStreaming() }) {
                        Text("Stop")
                    }
                } else {
                    Button(
                        onClick = {
                            val toSend = promptText
                            promptText = ""
                            controller.sendPrompt(toSend)
                        },
                        enabled = promptText.isNotBlank(),
                    ) {
                        Text("Send")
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
            onSaveOllamaUrl = { controller.saveOllamaUrl(it) },
            onDismiss = { showSettingsDialog = false },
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
private fun EmptyStudioPromptStarters(
    mode: AiStudioMode,
    onPickStarter: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val starters = listOf(
        "Explain the entities and Rhai scripts in my active scene.",
        "Plan a collectible coin pickup with a sensor trigger and sound effect.",
        "Check my script logs and suggest a deterministic .rgetest.json test.",
    )
    Column(
        modifier = modifier.padding(16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = "${mode.displayName} Mode (${mode.permissionBadge})",
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = mode.description,
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFF94A3B8),
        )
        Spacer(modifier = Modifier.height(16.dp))
        for (starter in starters) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .background(Color(0xFF1E293B), RoundedCornerShape(10.dp))
                    .clickable { onPickStarter(starter) }
                    .padding(12.dp),
            ) {
                Text(
                    text = starter,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFFE2E8F0),
                )
            }
        }
    }
}

@Composable
private fun ChatMessageBubble(message: AiMessageEntity) {
    val isUser = message.role == AiMessageRole.USER.name
    val bgColor = when {
        message.isError -> Color(0xFF7F1D1D)
        isUser -> Color(0xFF0369A1)
        else -> Color(0xFF1E293B)
    }
    val alignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart

    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = alignment) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .background(bgColor, RoundedCornerShape(12.dp))
                .padding(12.dp),
        ) {
            Text(
                text = if (isUser) "You" else "RGE AI",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFCBD5E1),
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = message.content.ifEmpty { "..." },
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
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
    onSaveOllamaUrl: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var apiKeyInput by remember { mutableStateOf("") }
    var ollamaInput by remember(state.ollamaBaseUrl) { mutableStateOf(state.ollamaBaseUrl) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Free-Only AI Providers") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = state.activeProvider == AiProviderKind.OPENROUTER_FREE,
                        onClick = { onSwitchProvider(AiProviderKind.OPENROUTER_FREE) },
                        label = { Text("OpenRouter Free") },
                    )
                    FilterChip(
                        selected = state.activeProvider == AiProviderKind.OLLAMA_LOCAL,
                        onClick = { onSwitchProvider(AiProviderKind.OLLAMA_LOCAL) },
                        label = { Text("Local Ollama") },
                    )
                }

                if (state.activeProvider == AiProviderKind.OPENROUTER_FREE) {
                    Text(
                        text = if (state.hasOpenRouterKey) {
                            "API Key: Stored in Android Keystore (Tink AES256-GCM)"
                        } else {
                            "API Key: Not configured (free tier: 20 RPM / 50 RPD)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                    )
                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it },
                        label = { Text("OpenRouter BYOK API Key") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                onSaveOpenRouterKey(apiKeyInput)
                                apiKeyInput = ""
                            },
                            enabled = apiKeyInput.isNotBlank(),
                        ) {
                            Text("Save Key")
                        }
                        if (state.hasOpenRouterKey) {
                            OutlinedButton(onClick = { onSaveOpenRouterKey("") }) {
                                Text("Clear Key")
                            }
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = ollamaInput,
                        onValueChange = { ollamaInput = it },
                        label = { Text("Ollama LAN URL (loopback / RFC 1918)") },
                        singleLine = true,
                    )
                    Button(onClick = { onSaveOllamaUrl(ollamaInput) }) {
                        Text("Save Ollama URL")
                    }
                }

                HorizontalDivider()
                Text(
                    text = "Verified Free Models (${state.availableModels.size})",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (state.isLoadingModels) {
                    CircularProgressIndicator()
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (model in state.availableModels.take(6)) {
                            val selected = model.id == state.selectedModelId
                            Text(
                                text = (if (selected) "● " else "○ ") + model.name,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (selected) Color(0xFF38BDF8) else Color.Unspecified,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectModel(model.id) }
                                    .padding(vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        },
    )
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
                "Sending a prompt to OpenRouter transmits your prompt and a compact summary of the active scene, entities, and scripts to the selected verified-free model. API keys are encrypted in Android Keystore and never exported into .rge archives. You can also use Local Ollama completely offline on your LAN.",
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
                    colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFF38BDF8)),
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
