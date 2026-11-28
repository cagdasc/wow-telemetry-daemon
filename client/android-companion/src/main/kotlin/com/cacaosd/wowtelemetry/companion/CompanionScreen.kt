package com.cacaosd.wowtelemetry.companion

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cacaosd.wowtelemetry.companion.network.CompanionConnectionStatus
import com.cacaosd.wowtelemetry.companion.speech.CompanionVoiceState

@Composable
fun CompanionScreen(
    state: CompanionUiState,
    hasAudioPermission: Boolean,
    onRequestPermission: () -> Unit,
    onUpdateHost: (String) -> Unit,
    onUpdatePort: (Int) -> Unit,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onStartListening: () -> Unit,
    onStopListening: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "WoW Telemetry Companion",
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        StatusBadge(connectionStatus = state.connectionStatus)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            )
        },
        modifier = modifier.fillMaxSize(),
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!hasAudioPermission) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Audio Permission Required",
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            text = "RECORD_AUDIO permission is required for hands-free voice commands.",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Button(onClick = onRequestPermission) {
                            Text("Grant Permission")
                        }
                    }
                }
            }

            // Connection Configuration Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Desktop Connection",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = state.host,
                            onValueChange = onUpdateHost,
                            label = { Text("Desktop Host / IP") },
                            modifier = Modifier.weight(0.65f),
                            singleLine = true,
                            enabled = state.connectionStatus == CompanionConnectionStatus.DISCONNECTED,
                        )
                        OutlinedTextField(
                            value = state.port.toString(),
                            onValueChange = { str -> str.toIntOrNull()?.let(onUpdatePort) },
                            label = { Text("Port") },
                            modifier = Modifier.weight(0.35f),
                            singleLine = true,
                            enabled = state.connectionStatus == CompanionConnectionStatus.DISCONNECTED,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        if (state.connectionStatus == CompanionConnectionStatus.DISCONNECTED) {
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

            // Large Trigger Button & Voice State
            Card(
                modifier = Modifier.fillMaxWidth(),
                elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    VoiceStateBadge(voiceState = state.voiceState)

                    if (state.partialTranscript.isNotEmpty()) {
                        Text(
                            text = "\"${state.partialTranscript}\"",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }

                    val buttonColor = when (state.voiceState) {
                        CompanionVoiceState.LISTENING -> Color(0xFFE53935)
                        CompanionVoiceState.SPEAKING -> Color(0xFFFB8C00)
                        else -> MaterialTheme.colorScheme.primary
                    }

                    val buttonLabel = when (state.voiceState) {
                        CompanionVoiceState.LISTENING -> "STOP LISTENING"
                        CompanionVoiceState.SPEAKING -> "STOP SPEAKING"
                        else -> "TAP TO SPEAK"
                    }

                    Button(
                        onClick = {
                            when (state.voiceState) {
                                CompanionVoiceState.LISTENING -> onStopListening()
                                CompanionVoiceState.SPEAKING -> onStartListening()
                                else -> onStartListening()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = buttonColor),
                        shape = CircleShape,
                        enabled = hasAudioPermission,
                        modifier = Modifier.size(160.dp),
                    ) {
                        Text(
                            text = buttonLabel,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                        )
                    }
                }
            }

            // Transcribed Command Card
            Card(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Last Transcribed Command",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                    Text(
                        text = state.lastTranscribedCommand ?: "No commands transcribed yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (state.lastTranscribedCommand != null) FontWeight.Medium else FontWeight.Normal,
                    )
                }
            }

            // Spoken Summary Card
            Card(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Last Spoken Summary",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                    Text(
                        text = state.lastSpokenSummary ?: "No spoken summaries received yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (state.lastSpokenSummary != null) FontWeight.Medium else FontWeight.Normal,
                    )
                }
            }

            if (state.errorMessage != null) {
                Text(
                    text = state.errorMessage,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun StatusBadge(connectionStatus: CompanionConnectionStatus) {
    val (color, text) = when (connectionStatus) {
        CompanionConnectionStatus.CONNECTED -> Color(0xFF4CAF50) to "Connected"
        CompanionConnectionStatus.CONNECTING -> Color(0xFFFFC107) to "Connecting"
        CompanionConnectionStatus.RECONNECTING -> Color(0xFFFF9800) to "Reconnecting"
        CompanionConnectionStatus.DISCONNECTED -> Color(0xFF9E9E9E) to "Disconnected"
    }
    Surface(
        color = color.copy(alpha = 0.2f),
        contentColor = color,
        shape = RoundedCornerShape(12.dp),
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
            Text(text = text, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun VoiceStateBadge(voiceState: CompanionVoiceState) {
    val (color, text) = when (voiceState) {
        CompanionVoiceState.IDLE -> Color(0xFF9E9E9E) to "Idle"
        CompanionVoiceState.LISTENING -> Color(0xFFE53935) to "Listening..."
        CompanionVoiceState.WAITING_FOR_DESKTOP -> Color(0xFF1E88E5) to "Processing..."
        CompanionVoiceState.SPEAKING -> Color(0xFFFB8C00) to "Speaking Summary..."
        CompanionVoiceState.ERROR -> Color(0xFFD32F2F) to "Error"
    }
    Surface(
        color = color.copy(alpha = 0.15f),
        contentColor = color,
        shape = RoundedCornerShape(16.dp),
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
        )
    }
}
