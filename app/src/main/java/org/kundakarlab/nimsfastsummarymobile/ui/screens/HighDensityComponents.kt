package org.kundakarlab.nimsfastsummarymobile.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.HighDensityBorder
import com.example.ui.theme.HighDensityCanvas
import com.example.ui.theme.HighDensityError
import com.example.ui.theme.HighDensityMutedLabel
import com.example.ui.theme.HighDensityOnPrimaryContainer
import com.example.ui.theme.HighDensityOnSurface
import com.example.ui.theme.HighDensityOnSurfaceVariant
import com.example.ui.theme.HighDensityPrimary
import com.example.ui.theme.HighDensityPrimaryContainer
import com.example.ui.theme.HighDensitySecondaryInk
import com.example.ui.theme.HighDensitySurface
import com.example.ui.theme.HighDensitySurfaceMuted
import com.example.ui.theme.JetBrainsMonoFamily
import org.kundakarlab.nimsfastsummarymobile.FetchPhase
import org.kundakarlab.nimsfastsummarymobile.ui.state.NimsRestUiState

@Composable
fun HighDensityHeader(
    hosCode: String,
    onNimsBadgeClick: () -> Unit,
    onSettingsClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(HighDensityCanvas)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onNimsBadgeClick)
                .padding(horizontal = 4.dp, vertical = 4.dp)
                .testTag("nims_login_badge")
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(HighDensityPrimary, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "N",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium
                )
            }
            Column {
                Text(
                    text = "NIMS REST",
                    color = HighDensityOnSurface,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "hosCode=$hosCode · Tap for NIMS Login",
                    color = HighDensityPrimary,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButton(
                onClick = onNimsBadgeClick,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(HighDensitySurfaceMuted)
                    .testTag("nims_portal_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Key,
                    contentDescription = "Optional NIMS Portal Login",
                    tint = HighDensityOnSurface
                )
            }
            IconButton(
                onClick = onSettingsClick,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(HighDensitySurfaceMuted)
                    .testTag("settings_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = "REST Settings and Diagnostics",
                    tint = HighDensityOnSurface
                )
            }
        }
    }
}

@Composable
fun SystemMonitorHeroCard(
    state: NimsRestUiState,
    modifier: Modifier = Modifier
) {
    val badgeLabel = when (state.fetchPhase) {
        FetchPhase.IDLE -> "STABLE"
        FetchPhase.FETCHING_REST, FetchPhase.FETCHING_PDFS, FetchPhase.PARSING -> "FETCHING"
        FetchPhase.READY -> "READY"
        FetchPhase.ERROR -> "ATTENTION"
    }
    val badgeBg = when (state.fetchPhase) {
        FetchPhase.ERROR -> HighDensityError
        else -> HighDensityPrimary
    }
    val animatedProgress by animateFloatAsState(
        targetValue = (state.progressPercent.coerceIn(0, 100)) / 100f,
        animationSpec = spring(),
        label = "hero_progress"
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(HighDensityPrimaryContainer, RoundedCornerShape(28.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "REST Pipeline Monitor",
                color = HighDensityOnPrimaryContainer,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Box(
                modifier = Modifier
                    .background(badgeBg, RoundedCornerShape(100.dp))
                    .padding(horizontal = 10.dp, vertical = 3.dp)
            ) {
                Text(
                    text = badgeLabel,
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = state.statusHeadline,
                color = HighDensityOnPrimaryContainer,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (state.activeCr.isNotBlank()) {
                Text(
                    text = "CR ${state.activeCr}",
                    color = HighDensityOnPrimaryContainer.copy(alpha = 0.72f),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                    maxLines = 1
                )
            }
        }

        Text(
            text = state.statusMessage,
            color = HighDensitySecondaryInk,
            style = MaterialTheme.typography.bodySmall
        )

        Spacer(Modifier.height(2.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(7.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color.White.copy(alpha = 0.45f))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animatedProgress)
                    .fillMaxHeight()
                    .background(badgeBg, RoundedCornerShape(4.dp))
            )
        }
    }
}

@Composable
fun HighDensityCard(
    modifier: Modifier = Modifier,
    cornerRadius: Int = 20,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().then(modifier),
        shape = RoundedCornerShape(cornerRadius.dp),
        border = BorderStroke(1.dp, HighDensityBorder),
        colors = CardDefaults.cardColors(containerColor = HighDensitySurface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
        }
    }
}

@Composable
fun StatusPillBadge(
    text: String,
    backgroundColor: Color = HighDensitySurfaceMuted,
    textColor: Color = HighDensityOnPrimaryContainer
) {
    Box(
        modifier = Modifier
            .background(backgroundColor, RoundedCornerShape(100.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text.ifBlank { "unknown" },
            color = textColor,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1
        )
    }
}

@Composable
fun SectionTitle(title: String, subtitle: String) {
    Column(modifier = Modifier.padding(vertical = 2.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = HighDensityOnSurface
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = HighDensityOnSurfaceVariant
        )
    }
}

@Composable
fun EmptyCard(text: String) {
    HighDensityCard {
        Text(
            text = text,
            color = HighDensityOnSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
fun SettingsAndDiagnosticsDialog(
    hosCode: String,
    diagnosticsSnapshot: String,
    onSaveHosCode: (String) -> Unit,
    onCopyDiagnostics: () -> Unit,
    onClearAllLocalData: () -> Unit,
    onDismiss: () -> Unit
) {
    var hosInput by remember(hosCode) { mutableStateOf(hosCode) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                "NIMS REST Settings",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "Direct HBIMS REST endpoint (no Railway server required):",
                    style = MaterialTheme.typography.bodySmall,
                    color = HighDensityOnSurfaceVariant
                )
                Text(
                    "nimsts.edu.in/HBIMS/services/restful/invService/reportList",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                    color = HighDensityPrimary
                )
                OutlinedTextField(
                    value = hosInput,
                    onValueChange = { hosInput = it.filter(Char::isDigit).take(10) },
                    label = { Text("Hospital Code (hosCode)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().testTag("hos_code_input")
                )

                if (diagnosticsSnapshot.isNotBlank()) {
                    Text(
                        "PHI-Free REST Telemetry",
                        style = MaterialTheme.typography.labelLarge,
                        color = HighDensityOnSurface
                    )
                    Text(
                        diagnosticsSnapshot,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        ),
                        color = HighDensityOnSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(HighDensityCanvas, RoundedCornerShape(12.dp))
                            .padding(10.dp)
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onCopyDiagnostics,
                        modifier = Modifier.weight(1f).minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Copy Logs")
                    }
                    OutlinedButton(
                        onClick = onClearAllLocalData,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = HighDensityError),
                        modifier = Modifier.weight(1f).minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Wipe Cache")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSaveHosCode(hosInput) },
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Text("Close")
            }
        }
    )
}
