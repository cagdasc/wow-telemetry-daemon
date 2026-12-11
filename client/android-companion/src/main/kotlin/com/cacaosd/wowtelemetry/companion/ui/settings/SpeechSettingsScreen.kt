package com.cacaosd.wowtelemetry.companion.ui.settings

import android.speech.RecognizerIntent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SettingsVoice
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.cacaosd.wowtelemetry.client.ui.theme.ChronicleGold
import com.cacaosd.wowtelemetry.client.ui.theme.ChronicleSurface
import com.cacaosd.wowtelemetry.client.ui.theme.ChronicleTextMuted
import com.cacaosd.wowtelemetry.client.ui.theme.ChronicleTextPrimary
import com.cacaosd.wowtelemetry.companion.SpeechSaveState
import com.cacaosd.wowtelemetry.companion.speech.SpeechConfig
import com.cacaosd.wowtelemetry.companion.speech.TtsEngineInfo
import com.cacaosd.wowtelemetry.companion.speech.VoiceInfo

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpeechSettingsScreen(
    config: SpeechConfig,
    availableVoices: List<VoiceInfo>,
    availableEngines: List<TtsEngineInfo>,
    onConfigChange: (SpeechConfig) -> Unit,
    saveState: SpeechSaveState,
    saveError: String?,
    onTestTts: () -> Unit,
    onBack: () -> Unit,
) {
    var localConfig by remember(config) { mutableStateOf(config) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(config) {
        localConfig = config
    }

    LaunchedEffect(saveState, saveError) {
        when (saveState) {
            SpeechSaveState.SAVED -> snackbarHostState.showSnackbar("Speech settings saved")
            SpeechSaveState.ERROR -> snackbarHostState.showSnackbar(saveError ?: "Could not save speech settings")
            else -> Unit
        }
    }

    fun updateDraft(update: (SpeechConfig) -> SpeechConfig) {
        val updated = update(localConfig)
        localConfig = updated
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Speech settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    TextButton(
                        onClick = { onConfigChange(localConfig) },
                        enabled = localConfig != config && saveState != SpeechSaveState.SAVING,
                    ) {
                        Text(if (saveState == SpeechSaveState.SAVING) "Saving..." else "Save")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                SettingsCard(
                    title = "Text-to-speech",
                    icon = { Icon(Icons.Filled.SettingsVoice, contentDescription = null) },
                ) {
                    SettingDropdown(
                        label = "TTS engine",
                        value = availableEngines.firstOrNull {
                            it.packageName == localConfig.ttsEnginePackageName
                        }?.label ?: if (localConfig.ttsEnginePackageName.isBlank()) {
                            "System default"
                        } else {
                            localConfig.ttsEnginePackageName
                        },
                        options = buildList {
                            add("System default" to "")
                            addAll(availableEngines.map { it.label to it.packageName })
                        },
                        onSelected = { packageName ->
                            updateDraft { it.copy(ttsEnginePackageName = packageName) }
                        },
                    )

                    SettingDropdown(
                        label = "Voice",
                        value = availableVoices.firstOrNull {
                            it.name == localConfig.ttsVoiceName
                        }?.name ?: "System default",
                        options = buildList {
                            add("System default" to "")
                            addAll(availableVoices.map { it.name to it.name })
                        },
                        onSelected = { voiceName ->
                            updateDraft { it.copy(ttsVoiceName = voiceName) }
                        },
                    )

                    SliderSetting(
                        label = "Speech rate",
                        value = localConfig.ttsSpeechRate,
                        valueRange = 0.25f..2f,
                        format = { "%.2f".format(it) },
                        onValueChange = { updateDraft { config -> config.copy(ttsSpeechRate = it) } },
                    )

                    SliderSetting(
                        label = "Pitch",
                        value = localConfig.ttsPitch,
                        valueRange = 0.1f..2f,
                        format = { "%.2f".format(it) },
                        onValueChange = { updateDraft { config -> config.copy(ttsPitch = it) } },
                    )

                    Button(
                        onClick = onTestTts,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Test TTS")
                    }
                }
            }

            item {
                SettingsCard(
                    title = "Speech recognition",
                    icon = { Icon(Icons.Filled.RecordVoiceOver, contentDescription = null) },
                ) {
                    OutlinedTextField(
                        value = localConfig.ttsLanguage,
                        onValueChange = { language ->
                            updateDraft {
                                it.copy(ttsLanguage = language, sttLanguage = language)
                            }
                        },
                        label = { Text("Language (BCP-47)") },
                        supportingText = { Text("Used by TTS and STT") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    SwitchSetting(
                        label = "Show partial results",
                        checked = localConfig.sttPartialResults,
                        onCheckedChange = {
                            updateDraft { config -> config.copy(sttPartialResults = it) }
                        },
                    )

                    OutlinedTextField(
                        value = localConfig.sttMaxResults.toString(),
                        onValueChange = { value ->
                            value.toIntOrNull()?.coerceIn(1, 10)?.let { maxResults ->
                                updateDraft { config -> config.copy(sttMaxResults = maxResults) }
                            }
                        },
                        label = { Text("Maximum results") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    SettingDropdown(
                        label = "Recognition model",
                        value = when (localConfig.sttLanguageModel) {
                            RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH -> "Web search"
                            else -> "Free form"
                        },
                        options = listOf(
                            "Free form" to RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                            "Web search" to RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH,
                        ),
                        onSelected = { model ->
                            updateDraft { config -> config.copy(sttLanguageModel = model) }
                        },
                    )
                }
            }

            item {
                SettingsCard(title = "Behavior") {
                    SwitchSetting(
                        label = "Stop TTS when listening",
                        checked = localConfig.autoStopTtsOnListening,
                        onCheckedChange = {
                            updateDraft { config -> config.copy(autoStopTtsOnListening = it) }
                        },
                    )
                    SwitchSetting(
                        label = "Queue speech during recognition",
                        checked = localConfig.enableDeferredSpeech,
                        onCheckedChange = {
                            updateDraft { config -> config.copy(enableDeferredSpeech = it) }
                        },
                    )
                }
            }

            item {
                Text(
                    text = "Volume follows Android system media controls.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ChronicleTextMuted,
                )
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    icon: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = ChronicleSurface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    icon?.invoke()
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = ChronicleGold,
                    )
                }
                content()
            },
        )
    }
}

@Composable
private fun SwitchSetting(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, color = ChronicleTextPrimary)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SliderSetting(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    format: (Float) -> String,
    onValueChange: (Float) -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, color = ChronicleTextPrimary)
            Text(format(value), color = ChronicleGold)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingDropdown(
    label: String,
    value: String,
    options: List<Pair<String, String>>,
    onSelected: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            options.forEach { (optionLabel, optionValue) ->
                DropdownMenuItem(
                    text = { Text(optionLabel) },
                    onClick = {
                        onSelected(optionValue)
                        expanded = false
                    },
                )
            }
        }
    }
}
