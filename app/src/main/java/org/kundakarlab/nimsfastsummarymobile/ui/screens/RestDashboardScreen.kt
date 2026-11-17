package org.kundakarlab.nimsfastsummarymobile.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddToDrive
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.HighDensityBorder
import com.example.ui.theme.HighDensityCanvas
import com.example.ui.theme.HighDensityError
import com.example.ui.theme.HighDensityMutedLabel
import com.example.ui.theme.HighDensityOnSurface
import com.example.ui.theme.HighDensityOnSurfaceVariant
import com.example.ui.theme.HighDensityPrimary
import com.example.ui.theme.HighDensityPrimaryContainer
import com.example.ui.theme.HighDensitySurface
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.StatusAmberAccent
import com.example.ui.theme.StatusGreenAccent
import com.example.ui.theme.StatusLavenderAccent
import com.example.ui.theme.StatusLavenderFill
import org.kundakarlab.nimsfastsummarymobile.ui.state.DriveSyncStatus
import org.kundakarlab.nimsfastsummarymobile.ui.state.LogTone
import org.kundakarlab.nimsfastsummarymobile.ui.state.NimsRestUiState

@Composable
fun RestDashboardScreen(
    state: NimsRestUiState,
    onCrChange: (String) -> Unit,
    onSelectRecentCr: (String) -> Unit,
    onFetchResults: () -> Unit,
    onCancelFetch: () -> Unit,
    onDriveSync: () -> Unit,
    onShareChatGpt: () -> Unit,
    onOpenLoginPortal: () -> Unit,
    onCopyLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SystemMonitorHeroCard(state = state)
        }

        item {
            HighDensityCard(cornerRadius = 24) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Patient CR Lookup",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = HighDensityOnSurface
                    )
                    StatusPillBadge(
                        text = "${state.crInput.length}/15 digits",
                        backgroundColor = if (state.crInput.length == 15) Color(0xFFE6F4EA) else HighDensityCanvas,
                        textColor = if (state.crInput.length == 15) StatusGreenAccent else HighDensityOnSurfaceVariant
                    )
                }

                OutlinedTextField(
                    value = state.crInput,
                    onValueChange = onCrChange,
                    label = { Text("15-Digit NIMS CR Number") },
                    placeholder = {
                        Text(
                            "331012600686532",
                            style = MaterialTheme.typography.bodyLarge.copy(fontFamily = JetBrainsMonoFamily)
                        )
                    },
                    textStyle = MaterialTheme.typography.titleMedium.copy(fontFamily = JetBrainsMonoFamily),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Search
                    ),
                    keyboardActions = KeyboardActions(onSearch = { onFetchResults() }),
                    trailingIcon = {
                        Row {
                            if (state.crInput.isEmpty()) {
                                IconButton(
                                    onClick = {
                                        val pasted = clipboard.getText()?.text.orEmpty().filter(Char::isDigit).take(15)
                                        if (pasted.isNotBlank()) onCrChange(pasted)
                                    },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Icon(Icons.Default.ContentPaste, contentDescription = "Paste CR Number")
                                }
                            } else {
                                IconButton(
                                    onClick = { onCrChange("") },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Icon(Icons.Default.Clear, contentDescription = "Clear CR Number")
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("cr_input")
                )

                if (state.recentCrs.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(state.recentCrs) { cr ->
                            AssistChip(
                                onClick = { onSelectRecentCr(cr) },
                                label = {
                                    Text(
                                        cr,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily)
                                    )
                                },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onFetchResults,
                        enabled = !state.isFetching && state.crInput.length == 15,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("fetch_rest_button")
                    ) {
                        Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (state.isFetching) "Fetching REST…" else "Fetch Results (No Login)")
                    }
                    if (state.isFetching) {
                        OutlinedButton(
                            onClick = onCancelFetch,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .height(50.dp)
                                .testTag("cancel_fetch_button")
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = "Stop Fetch")
                            Spacer(Modifier.width(4.dp))
                            Text("Stop")
                        }
                    }
                }

                AnimatedVisibility(visible = state.pdfAuthRequiredCount > 0) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFFFFF3CD))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${state.pdfAuthRequiredCount} PDF(s) require NIMS session cookies.",
                            color = StatusAmberAccent,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onOpenLoginPortal,
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Text("Sign In")
                        }
                    }
                }
            }
        }

        // High Density 2-column quick integration cards
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                IntegrationTileCard(
                    title = "Google Drive",
                    subtitle = when (state.driveStatus) {
                        DriveSyncStatus.SYNCED -> "Synced ${state.driveResult?.uploadedFiles?.size ?: 0} file(s)"
                        DriveSyncStatus.UPLOADING, DriveSyncStatus.AUTHORIZING -> "Syncing…"
                        DriveSyncStatus.ERROR -> "Retry Drive sync"
                        DriveSyncStatus.IDLE -> if (state.uiSummary != null) "Save CR folder" else "Fetch CR first"
                    },
                    iconTint = StatusLavenderAccent,
                    iconBg = StatusLavenderFill,
                    icon = { Icon(Icons.Default.AddToDrive, contentDescription = "Google Drive", tint = StatusLavenderAccent, modifier = Modifier.size(20.dp)) },
                    enabled = state.uiSummary != null && state.driveStatus != DriveSyncStatus.UPLOADING,
                    onClick = onDriveSync,
                    modifier = Modifier.weight(1f).testTag("drive_sync_card")
                )

                IntegrationTileCard(
                    title = "Ask ChatGPT",
                    subtitle = if (state.uiSummary != null) {
                        "Share JSON + Prompt"
                    } else {
                        "Fetch CR first"
                    },
                    iconTint = HighDensityPrimary,
                    iconBg = HighDensityPrimaryContainer,
                    icon = { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Share to ChatGPT", tint = HighDensityPrimary, modifier = Modifier.size(20.dp)) },
                    enabled = state.uiSummary != null,
                    onClick = onShareChatGpt,
                    modifier = Modifier.weight(1f).testTag("chatgpt_share_card")
                )
            }
        }

        // High Density Process Logs Card
        item {
            HighDensityCard(cornerRadius = 28) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "REST PIPELINE LOGS",
                        style = MaterialTheme.typography.labelMedium,
                        color = HighDensityOnSurfaceVariant,
                        letterSpacing = 0.8.sp
                    )
                    TextButton(
                        onClick = onCopyLogs,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("copy_logs_button")
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Copy Diagnostics")
                    }
                }

                if (state.pipelineLogs.isEmpty()) {
                    Text(
                        text = "No REST calls recorded yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = HighDensityMutedLabel
                    )
                } else {
                    state.pipelineLogs.take(8).forEach { entry ->
                        val barColor = when (entry.tone) {
                            LogTone.SUCCESS -> Color(0xFF22C55E)
                            LogTone.WARNING -> Color(0xFFF59E0B)
                            LogTone.ERROR -> HighDensityError
                            LogTone.INFO -> HighDensityMutedLabel
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(4.dp)
                                    .height(34.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(barColor)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = entry.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = HighDensityOnSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = entry.timestamp,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = JetBrainsMonoFamily,
                                            fontWeight = FontWeight.Normal
                                        ),
                                        color = HighDensityMutedLabel
                                    )
                                }
                                Text(
                                    text = entry.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = HighDensityOnSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IntegrationTileCard(
    title: String,
    subtitle: String,
    iconTint: Color,
    iconBg: Color,
    icon: @Composable () -> Unit,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(18.dp))
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, HighDensityBorder),
        colors = CardDefaults.cardColors(
            containerColor = if (enabled) HighDensitySurface else HighDensitySurface.copy(alpha = 0.65f)
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(iconBg, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                icon()
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = if (enabled) HighDensityOnSurface else HighDensityMutedLabel
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (enabled) HighDensityOnSurfaceVariant else HighDensityMutedLabel,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
