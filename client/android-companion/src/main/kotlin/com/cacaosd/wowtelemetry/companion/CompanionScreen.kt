package com.cacaosd.wowtelemetry.companion

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cacaosd.wowtelemetry.companion.network.CompanionConnectionStatus
import com.cacaosd.wowtelemetry.companion.speech.CompanionVoiceState
import com.cacaosd.wowtelemetry.companion.theme.ChronicleArcane
import com.cacaosd.wowtelemetry.companion.theme.ChronicleError
import com.cacaosd.wowtelemetry.companion.theme.ChronicleSuccess
import com.cacaosd.wowtelemetry.companion.theme.ChronicleTextMuted
import com.cacaosd.wowtelemetry.companion.theme.ChronicleWarning
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompanionScreen(
    state: CompanionUiState,
    hasAudioPermission: Boolean,
    onRequestPermission: () -> Unit,
    onUpdateHost: (String) -> Unit,
    onUpdatePort: (Int) -> Unit,
    onToggleConnectionConfig: () -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onStartListening: () -> Unit,
    onStopListening: () -> Unit,
    onStopSpeaking: () -> Unit,
    onToggleExpansion: (String) -> Unit,
    onReplayMessage: (CompanionChatMessage) -> Unit,
    onClearMessages: () -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()

    // Auto-scroll to bottom when new messages arrive or active bubble fills
    LaunchedEffect(state.messages.size, state.messages.lastOrNull()?.fullText) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.size - 1)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Text(
                            text = "WoW Companion",
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                        )
                        StatusBadge(
                            connectionStatus = state.connectionStatus,
                            onClick = onToggleConnectionConfig,
                        )
                    }
                },
                actions = {
                    if (state.connectionStatus != CompanionConnectionStatus.DISCONNECTED) {
                        IconButton(onClick = onToggleConnectionConfig) {
                            Icon(
                                imageVector = if (state.isConnectionConfigExpanded) {
                                    Icons.Default.KeyboardArrowUp
                                } else {
                                    Icons.Default.Settings
                                },
                                contentDescription = "Connection Settings",
                            )
                        }
                    }

                    if (state.messages.isNotEmpty()) {
                        IconButton(onClick = onClearMessages) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "Clear Feed",
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
            )
        },
        bottomBar = {
            CompanionVoiceControlBar(
                voiceState = state.voiceState,
                isNarrating = state.isNarrating,
                partialTranscript = state.partialTranscript,
                hasAudioPermission = hasAudioPermission,
                onStartListening = onStartListening,
                onStopListening = onStopListening,
                onStopSpeaking = onStopSpeaking,
            )
        },
        modifier = modifier
            .fillMaxSize()
            .safeDrawingPadding(),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            // Collapsible Desktop Connection Configuration
            AnimatedVisibility(
                visible = state.isConnectionConfigExpanded || state.connectionStatus == CompanionConnectionStatus.DISCONNECTED,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                ConnectionConfigCard(
                    host = state.host,
                    port = state.port,
                    status = state.connectionStatus,
                    onUpdateHost = onUpdateHost,
                    onUpdatePort = onUpdatePort,
                    onConnect = onConnect,
                    onDisconnect = onDisconnect,
                )
            }

            // Audio Permission Warning
            if (!hasAudioPermission) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(28.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Microphone Permission Required",
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                fontSize = 14.sp,
                            )
                            Text(
                                text = "Required for hands-free voice commands.",
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                fontSize = 12.sp,
                            )
                        }
                        Button(
                            onClick = onRequestPermission,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        ) {
                            Text("Grant", fontSize = 12.sp)
                        }
                    }
                }
            }

            // Transient Error Banner
            if (state.errorMessage != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = state.errorMessage,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = onDismissError,
                            modifier = Modifier.size(24.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Dismiss",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            // Chat Message Feed
            if (state.messages.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                            modifier = Modifier.size(54.dp),
                        )
                        Text(
                            text = "Companion Feed Ready",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = if (state.connectionStatus == CompanionConnectionStatus.CONNECTED) {
                                "Connected to desktop. Tap the microphone to speak a voice command, or listen as combat narration arrives live."
                            } else {
                                "Connect to your desktop client IP above to receive live battle summaries and audio callouts."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.outline,
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(horizontal = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(vertical = 12.dp),
                ) {
                    items(
                        items = state.messages,
                        key = { it.id },
                    ) { message ->
                        when (message.sender) {
                            MessageSender.USER -> UserMessageBubble(message = message)
                            MessageSender.ASSISTANT -> AssistantMessageBubble(
                                message = message,
                                isNarrating = state.isNarrating,
                                onToggleExpansion = { onToggleExpansion(message.id) },
                                onReplay = { onReplayMessage(message) },
                            )

                            MessageSender.SYSTEM -> SystemMessagePill(message = message)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UserMessageBubble(message: CompanionChatMessage) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
    ) {
        Column(
            horizontalAlignment = Alignment.End,
            modifier = Modifier.widthIn(max = 300.dp),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(16.dp, 4.dp, 16.dp, 16.dp),
                shadowElevation = 1.dp,
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Mic,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "Voice Command",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = message.fullText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            Text(
                text = formatTime(message.timestamp),
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(top = 2.dp, end = 4.dp),
            )
        }
    }
}

@Composable
private fun AssistantMessageBubble(
    message: CompanionChatMessage,
    isNarrating: Boolean,
    onToggleExpansion: () -> Unit,
    onReplay: () -> Unit,
) {
    val hasDistinctSummary = !message.ttsSummary.isNullOrBlank() && message.ttsSummary != message.fullText
    val canReplay = !isNarrating && !message.isNarrating && message.fullText.isNotBlank()

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start,
    ) {
        Column(
            horizontalAlignment = Alignment.Start,
            modifier = Modifier.widthIn(max = 330.dp),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(4.dp, 16.dp, 16.dp, 16.dp),
                shadowElevation = 2.dp,
                modifier = Modifier.animateContentSize(),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    // Header row with speaker indicator and replay action
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.FlashOn,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "Combat Narration",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        IconButton(
                            onClick = onReplay,
                            enabled = canReplay,
                            modifier = Modifier.size(24.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = "Replay Speech",
                                tint = if (canReplay) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                                },
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    if (message.isNarrating && message.fullText.isBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "Narration started",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            ThreeDotLoadingAnimation()
                        }
                    } else {
                        // Spoken summary callout box if available
                    if (hasDistinctSummary) {
                        Surface(
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(8.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.RecordVoiceOver,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = message.ttsSummary.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }

                    // Detailed combat text block (collapsible if long)
                    if (message.isCollapsible) {
                        if (!message.isExpanded) {
                            // Collapsed state: truncated preview
                            Text(
                                text = message.fullText,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onToggleExpansion() }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "Show full report (${message.fullText.length} chars)",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowDown,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        } else {
                            // Expanded state: full text with collapse toggle
                            Text(
                                text = message.fullText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onToggleExpansion() }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "Show less",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowUp,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    } else {
                        // Short text: shown directly without collapsible block
                        Text(
                            text = message.fullText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    }
                }
            }
            Text(
                text = formatTime(message.timestamp),
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(top = 2.dp, start = 4.dp),
            )
        }
    }
}

@Composable
private fun SystemMessagePill(message: CompanionChatMessage) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
            shape = RoundedCornerShape(12.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.FlashOn,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = message.fullText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
private fun ConnectionConfigCard(
    host: String,
    port: Int,
    status: CompanionConnectionStatus,
    onUpdateHost: (String) -> Unit,
    onUpdatePort: (Int) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(12.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Desktop Connection Settings",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = host,
                    onValueChange = onUpdateHost,
                    label = { Text("Desktop LAN IP") },
                    modifier = Modifier.weight(0.68f),
                    singleLine = true,
                    enabled = status == CompanionConnectionStatus.DISCONNECTED,
                )
                OutlinedTextField(
                    value = port.toString(),
                    onValueChange = { str -> str.toIntOrNull()?.let(onUpdatePort) },
                    label = { Text("Port") },
                    modifier = Modifier.weight(0.32f),
                    singleLine = true,
                    enabled = status == CompanionConnectionStatus.DISCONNECTED,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                if (status == CompanionConnectionStatus.DISCONNECTED) {
                    Button(onClick = onConnect) {
                        Text("Connect")
                    }
                } else {
                    OutlinedButton(onClick = onDisconnect) {
                        Text("Disconnect")
                    }
                }
            }
        }
    }
}

@Composable
private fun ThreeDotLoadingAnimation(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "narration_dots")
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(3) { index ->
            val progress by transition.animateFloat(
                initialValue = 0.3f,
                targetValue = 1.0f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 450, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse,
                    initialStartOffset = StartOffset(index * 150),
                ),
                label = "dot_$index",
            )
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .scale(0.75f + 0.25f * progress)
                    .alpha(progress)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
            )
        }
    }
}

@Composable
private fun CompanionVoiceControlBar(
    voiceState: CompanionVoiceState,
    isNarrating: Boolean,
    partialTranscript: String,
    hasAudioPermission: Boolean,
    onStartListening: () -> Unit,
    onStopListening: () -> Unit,
    onStopSpeaking: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 8.dp,
        shadowElevation = 8.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Live Speech Transcript Overlay
            AnimatedVisibility(
                visible = partialTranscript.isNotEmpty(),
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Mic,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "\"$partialTranscript\"",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                        )
                    }
                }
            }

            // Controls row: [Stop TTS button if speaking] - [Central Mic] - [Status pill]
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // Left action: Stop TTS button (visible when speaking)
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (voiceState == CompanionVoiceState.SPEAKING) {
                        FilledTonalButton(
                            onClick = onStopSpeaking,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.VolumeOff,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(text = "Stop Speech", fontSize = 12.sp)
                        }
                    }
                }

                // Center action: Pulsing Mic Button
                val isListening = voiceState == CompanionVoiceState.LISTENING
                val transition = rememberInfiniteTransition(label = "mic_pulse")
                val pulseScale by transition.animateFloat(
                    initialValue = 1.0f,
                    targetValue = if (isListening) 1.15f else 1.0f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(durationMillis = 600, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse,
                    ),
                    label = "pulse_scale",
                )

                val buttonColor = when (voiceState) {
                    CompanionVoiceState.LISTENING -> ChronicleError
                    CompanionVoiceState.SPEAKING -> ChronicleWarning
                    else -> MaterialTheme.colorScheme.primary
                }

                val isTtsActionEnabled = hasAudioPermission && (
                        !isNarrating ||
                                voiceState == CompanionVoiceState.SPEAKING ||
                                voiceState == CompanionVoiceState.LISTENING
                        )

                Button(
                    onClick = {
                        when (voiceState) {
                            CompanionVoiceState.LISTENING -> onStopListening()
                            CompanionVoiceState.SPEAKING -> onStopSpeaking()
                            else -> onStartListening()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = buttonColor),
                    shape = CircleShape,
                    enabled = isTtsActionEnabled,
                    modifier = Modifier
                        .size(64.dp)
                        .scale(if (isListening) pulseScale else 1.0f),
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Icon(
                        imageVector = when (voiceState) {
                            CompanionVoiceState.LISTENING -> Icons.Default.Stop
                            CompanionVoiceState.SPEAKING -> Icons.AutoMirrored.Filled.VolumeOff
                            else -> Icons.Default.Mic
                        },
                        contentDescription = when (voiceState) {
                            CompanionVoiceState.LISTENING -> "Stop Listening"
                            CompanionVoiceState.SPEAKING -> "Stop Speaking"
                            else -> "Tap to Speak"
                        },
                        tint = Color.White,
                        modifier = Modifier.size(28.dp),
                    )
                }

                // Right status label
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    VoiceStateBadge(voiceState = voiceState)
                }
            }
        }
    }
}

@Composable
private fun StatusBadge(
    connectionStatus: CompanionConnectionStatus,
    onClick: () -> Unit,
) {
    val (color, text) = when (connectionStatus) {
        CompanionConnectionStatus.CONNECTED -> ChronicleSuccess to "Connected"
        CompanionConnectionStatus.CONNECTING -> ChronicleWarning to "Connecting"
        CompanionConnectionStatus.RECONNECTING -> ChronicleWarning to "Reconnecting"
        CompanionConnectionStatus.DISCONNECTED -> ChronicleTextMuted to "Disconnected"
    }
    Surface(
        color = color.copy(alpha = 0.2f),
        contentColor = color,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.clickable { onClick() },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(color, CircleShape)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(text = text, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun VoiceStateBadge(voiceState: CompanionVoiceState) {
    val (color, text) = when (voiceState) {
        CompanionVoiceState.IDLE -> ChronicleTextMuted to "Ready"
        CompanionVoiceState.LISTENING -> ChronicleError to "Listening..."
        CompanionVoiceState.WAITING_FOR_DESKTOP -> ChronicleArcane to "Processing..."
        CompanionVoiceState.SPEAKING -> ChronicleWarning to "Speaking..."
        CompanionVoiceState.ERROR -> ChronicleError to "Error"
    }
    Surface(
        color = color.copy(alpha = 0.15f),
        contentColor = color,
        shape = RoundedCornerShape(12.dp),
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            fontWeight = FontWeight.SemiBold,
            fontSize = 11.sp,
        )
    }
}

private fun formatTime(millis: Long): String {
    val formatter = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    return formatter.format(Date(millis))
}
