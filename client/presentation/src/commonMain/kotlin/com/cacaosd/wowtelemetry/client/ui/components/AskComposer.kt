package com.cacaosd.wowtelemetry.client.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cacaosd.wowtelemetry.client.encounterSelectionAvailable
import com.cacaosd.wowtelemetry.client.scopeLabel
import com.cacaosd.wowtelemetry.client.toggleEncounterSelection
import com.cacaosd.wowtelemetry.client.ui.theme.ChronicleBorder
import com.cacaosd.wowtelemetry.client.ui.theme.ChronicleError
import com.cacaosd.wowtelemetry.client.ui.theme.ChronicleGold
import com.cacaosd.wowtelemetry.client.ui.theme.ChronicleSurface
import com.cacaosd.wowtelemetry.client.ui.theme.ChronicleTextMuted
import com.cacaosd.wowtelemetry.combatlog.CombatLogAnalyzer
import com.cacaosd.wowtelemetry.combatlog.EncounterOption

/** Question box. Answers come from computed statistics; the log rows themselves are never shown. */
@Composable
fun AskComposer(
    analyzedEvents: Long,
    isAnswering: Boolean,
    isProcessingSession: Boolean,
    error: String?,
    encounters: List<EncounterOption>,
    selectedEncounterIds: Set<Long>?,
    onSelectEncounters: (Set<Long>?) -> Unit,
    fullEncounterDetail: Boolean,
    onFullEncounterDetailChange: (Boolean) -> Unit,
    onAsk: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var text by rememberSaveable { mutableStateOf("") }
    var scopeExpanded by remember { mutableStateOf(false) }
    val hasData = analyzedEvents > 0
    val selected = encounters.filter { selectedEncounterIds != null && it.id in selectedEncounterIds }
    val scopeAvailable = encounterSelectionAvailable(selectedEncounterIds, encounters)
    val canSend = hasData && scopeAvailable && !isAnswering && !isProcessingSession && text.isNotBlank()
    val send = {
        if (canSend) {
            onAsk(text)
            text = ""
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = ChronicleSurface,
        border = BorderStroke(1.dp, ChronicleBorder),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { scopeExpanded = true },
                    enabled = hasData && !isProcessingSession && (encounters.isNotEmpty() || selectedEncounterIds != null),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Question scope: " + when {
                            selectedEncounterIds == null -> "All combat data"
                            !scopeAvailable -> "Encounter unavailable — choose another"
                            selected.size == 1 -> selected.single().scopeLabel()
                            else -> "${selected.size} encounters selected"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                DropdownMenu(expanded = scopeExpanded, onDismissRequest = { scopeExpanded = false }) {
                    DropdownMenuItem(
                        text = { Text("All combat data (all encounters)") },
                        leadingIcon = { Checkbox(checked = selectedEncounterIds == null, onCheckedChange = null) },
                        modifier = Modifier.semantics {
                            stateDescription = if (selectedEncounterIds == null) "Selected" else "Not selected"
                        },
                        onClick = { scopeExpanded = false; onSelectEncounters(null) },
                    )
                    encounters.forEach { encounter ->
                        DropdownMenuItem(
                            text = { Text(encounter.scopeLabel()) },
                            leadingIcon = {
                                Checkbox(
                                    checked = selectedEncounterIds?.contains(encounter.id) == true,
                                    onCheckedChange = null
                                )
                            },
                            modifier = Modifier.semantics {
                                stateDescription =
                                    if (selectedEncounterIds?.contains(encounter.id) == true) "Selected" else "Not selected"
                            },
                            onClick = {
                                onSelectEncounters(toggleEncounterSelection(selectedEncounterIds, encounter.id))
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Done") },
                        onClick = { scopeExpanded = false },
                    )
                }
            }
            if (selectedEncounterIds != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(
                        value = fullEncounterDetail,
                        enabled = hasData && !isProcessingSession,
                        role = Role.Checkbox,
                        onValueChange = onFullEncounterDetailChange,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = fullEncounterDetail, onCheckedChange = null)
                    Text("Full retained detail for selected encounters", style = MaterialTheme.typography.bodyMedium)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.weight(1f),
                    label = { Text("Question") },
                    placeholder = { Text("Ask about your logs, e.g. who took the most damage?") },
                    singleLine = true,
                    enabled = hasData,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                )
                Button(
                    onClick = { send() },
                    enabled = canSend,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ChronicleGold,
                        contentColor = Color(0xFF1E1602),
                    ),
                ) {
                    Text(if (isAnswering) "Thinking…" else "Ask")
                }
            }
            Text(
                text = when {
                    error != null -> error
                    isProcessingSession -> "Wait for processing to finish before asking."
                    !scopeAvailable -> "A selected encounter is no longer available. Choose another scope."
                    fullEncounterDetail && selectedEncounterIds != null ->
                        "Full detail removes summary limits, but retained event and model context limits still apply."

                    selected.size > CombatLogAnalyzer.QUESTION_MAX_ENCOUNTERS ->
                        "Only the oldest ${CombatLogAnalyzer.QUESTION_MAX_ENCOUNTERS} selected encounters will be included."
                    hasData -> "Answers use statistics computed from $analyzedEvents events. Log lines are not shown."
                    else -> "Process some combat events first, then ask questions about them."
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (error != null) ChronicleError else ChronicleTextMuted,
            )
        }
    }
}
