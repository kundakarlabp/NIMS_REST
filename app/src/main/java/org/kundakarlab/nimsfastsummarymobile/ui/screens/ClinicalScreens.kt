package org.kundakarlab.nimsfastsummarymobile.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddToDrive
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.HighDensityCanvas
import com.example.ui.theme.HighDensityError
import com.example.ui.theme.HighDensityMutedLabel
import com.example.ui.theme.HighDensityOnPrimaryContainer
import com.example.ui.theme.HighDensityOnSurface
import com.example.ui.theme.HighDensityOnSurfaceVariant
import com.example.ui.theme.HighDensityPrimary
import com.example.ui.theme.HighDensitySurfaceMuted
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.StatusAmberAccent
import com.example.ui.theme.StatusAmberFill
import com.example.ui.theme.StatusGreenAccent
import com.example.ui.theme.StatusGreenFill
import com.example.ui.theme.StatusLowBlueAccent
import com.example.ui.theme.StatusLowBlueFill
import org.kundakarlab.nimsfastsummarymobile.data.processing.DateNormalizer
import org.kundakarlab.nimsfastsummarymobile.ui.models.Abnormality
import org.kundakarlab.nimsfastsummarymobile.ui.models.UiCultureRow
import org.kundakarlab.nimsfastsummarymobile.ui.models.UiLabTrendRow
import org.kundakarlab.nimsfastsummarymobile.ui.models.UiSourceReport
import org.kundakarlab.nimsfastsummarymobile.ui.models.UiSummary
import org.kundakarlab.nimsfastsummarymobile.ui.state.DriveSyncStatus
import org.kundakarlab.nimsfastsummarymobile.ui.state.NimsRestUiState

@Composable
fun ReportsScreen(
    reports: List<UiSourceReport>,
    metadataOnlyCount: Int,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            val parsed = reports.count { !it.hasError && !it.notes.contains("metadata only", true) }
            val failed = reports.count { it.hasError }
            SectionTitle(
                "Source Reports",
                "${reports.size} total · $parsed parsed · $metadataOnlyCount metadata-only · $failed unsupported"
            )
        }
        if (reports.isEmpty()) {
            item { EmptyCard("Enter a 15-digit CR on the REST tab and tap Fetch Results.") }
        }
        items(reports) { report ->
            val significantNotes = report.notes.split(";").map { it.trim() }.filter { note ->
                note.isNotBlank() && !note.contains("Processed from PDF on-device", true)
            }
            val isMetaOnly = report.notes.contains("metadata only", true)
            val hasMeaningfulWarning = significantNotes.isNotEmpty()

            HighDensityCard {
                Row(verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            report.reportName.ifBlank { "Unnamed report" },
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.bodyMedium,
                            color = HighDensityOnSurface
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (report.dateSent.isNotBlank()) {
                                Text(
                                    report.dateSent,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                                    color = HighDensityOnSurfaceVariant
                                )
                            }
                            if (report.type.isNotBlank() && !report.type.equals("other", true)) {
                                Text(
                                    "· ${report.type.uppercase()}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = HighDensityMutedLabel
                                )
                            }
                        }
                    }
                    val pillBg = when {
                        report.hasError -> Color(0xFFFFDAD6)
                        isMetaOnly -> Color(0xFFFFF3CD)
                        hasMeaningfulWarning -> StatusAmberFill
                        else -> StatusGreenFill
                    }
                    val pillText = when {
                        report.hasError -> HighDensityError
                        isMetaOnly -> StatusAmberAccent
                        hasMeaningfulWarning -> StatusAmberAccent
                        else -> StatusGreenAccent
                    }
                    StatusPillBadge(
                        text = if (isMetaOnly) "METADATA" else report.status.uppercase(),
                        backgroundColor = pillBg,
                        textColor = pillText
                    )
                }

                if (hasMeaningfulWarning) {
                    significantNotes.forEach { note ->
                        Text(note, color = StatusAmberAccent, style = MaterialTheme.typography.bodySmall)
                    }
                } else if (report.hasError) {
                    Text(
                        report.notes.ifBlank { "Report format not supported." },
                        color = HighDensityError,
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = StatusGreenAccent, modifier = Modifier.size(14.dp))
                        Text("Parsed on-device", style = MaterialTheme.typography.labelSmall, color = StatusGreenAccent)
                    }
                }
            }
        }
    }
}

@Composable
fun TrendsScreen(rows: List<UiLabTrendRow>, modifier: Modifier = Modifier) {
    var filterFrom by remember { mutableStateOf("") }
    var filterTo by remember { mutableStateOf("") }

    val filtered = remember(rows, filterFrom, filterTo) {
        val fromEpoch = if (filterFrom.isBlank()) null else DateNormalizer.normalize(filterFrom).sortEpoch
        val toEpoch = if (filterTo.isBlank()) null else DateNormalizer.normalize(filterTo).sortEpoch

        if (fromEpoch == null && toEpoch == null) {
            rows
        } else {
            rows.mapNotNull { row ->
                val filteredHistory = row.history.filter { (date, _) ->
                    val epoch = DateNormalizer.normalize(date).sortEpoch ?: return@filter true
                    (fromEpoch == null || epoch >= fromEpoch) && (toEpoch == null || epoch <= toEpoch)
                }
                if (filteredHistory.isEmpty()) return@mapNotNull null
                val latestEntry = filteredHistory.first()
                val previousEntry = filteredHistory.drop(1).firstOrNull()
                row.copy(
                    latestValue = latestEntry.second,
                    latestDate = latestEntry.first,
                    previousValue = previousEntry?.second,
                    previousDate = previousEntry?.first,
                    history = filteredHistory
                )
            }
        }
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            SectionTitle(
                "Lab Trends",
                "${filtered.size} parameters${if (filtered.size != rows.size) " (filtered from ${rows.size})" else ""}"
            )
        }

        item {
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = HighDensitySurfaceMuted.copy(alpha = 0.45f))
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Filter by date range", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = filterFrom,
                            onValueChange = { filterFrom = it },
                            label = { Text("From (e.g. 01-Jan-2026)") },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall
                        )
                        OutlinedTextField(
                            value = filterTo,
                            onValueChange = { filterTo = it },
                            label = { Text("To (e.g. 31-Dec-2026)") },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (filterFrom.isNotBlank() || filterTo.isNotBlank()) {
                        TextButton(
                            onClick = { filterFrom = ""; filterTo = "" },
                            modifier = Modifier.align(Alignment.End).minimumInteractiveComponentSize()
                        ) {
                            Text("Clear filter")
                        }
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                EmptyCard(
                    if (rows.isEmpty()) "No numeric lab trends parsed yet. Ensure PDF tokens or values are available."
                    else "No trends match the selected date range."
                )
            }
        } else {
            val groups = filtered.groupBy { row -> categorizeLab(row.parameter) }
            groups.entries.sortedBy { it.key }.forEach { (group, groupRows) ->
                item {
                    Text(
                        group,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = HighDensityPrimary,
                        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                    )
                }
                items(groupRows) { row ->
                    LabTrendCard(row)
                }
            }
        }
    }
}

@Composable
private fun LabTrendCard(row: UiLabTrendRow) {
    val (pillBg, pillText) = abnormalityPalette(row.abnormality)
    HighDensityCard {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(row.parameter, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                if (row.history.size > 1) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        row.history.take(6).joinToString("  ·  ") { (d, v) -> "${d.replace("-", "/")}: $v" },
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                        color = HighDensityOnSurfaceVariant
                    )
                }
                if (row.trendText.isNotBlank() && row.trendText != "auto-parsed" && row.trendText != "insufficient data") {
                    Spacer(Modifier.height(6.dp))
                    StatusPillBadge(
                        text = row.trendText.uppercase(),
                        backgroundColor = when {
                            row.trendText.contains("ris", true) -> Color(0xFFFFE2E0)
                            row.trendText.contains("fall", true) -> StatusGreenFill
                            else -> HighDensityCanvas
                        },
                        textColor = HighDensityOnSurface
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    row.latestValue.ifBlank { "—" },
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium.copy(fontFamily = JetBrainsMonoFamily),
                    color = if (row.abnormality == Abnormality.NORMAL || row.abnormality == Abnormality.UNKNOWN) HighDensityOnSurface else pillText
                )
                if (row.latestDate.isNotBlank()) {
                    Text(
                        row.latestDate,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                        color = HighDensityMutedLabel
                    )
                }
                if (row.abnormality != Abnormality.NORMAL && row.abnormality != Abnormality.UNKNOWN) {
                    Spacer(Modifier.height(4.dp))
                    StatusPillBadge(text = row.abnormality.name, backgroundColor = pillBg, textColor = pillText)
                }
                if (!row.previousValue.isNullOrBlank()) {
                    Text(
                        "prev: ${row.previousValue}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                        color = HighDensityMutedLabel
                    )
                }
            }
        }
    }
}

@Composable
fun CulturesScreen(rows: List<UiCultureRow>, modifier: Modifier = Modifier) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item { SectionTitle("Cultures", "${rows.size} microbiology result(s)") }
        if (rows.isEmpty()) item { EmptyCard("No culture data parsed yet.") }
        items(rows) { row ->
            val isPositive = row.status.contains("growth_detected", true)
            val growthBg = when {
                row.status.contains("no_growth", true) -> StatusGreenFill
                isPositive -> StatusAmberFill
                else -> HighDensitySurfaceMuted
            }
            val growthText = when {
                row.status.contains("no_growth", true) -> StatusGreenAccent
                isPositive -> StatusAmberAccent
                else -> HighDensityOnSurface
            }
            val displayOrganism = when {
                row.organism.isNotBlank() &&
                    !row.organism.equals("growth_detected", true) &&
                    !row.organism.equals("no_growth", true) -> row.organism
                isPositive -> "Growth detected"
                row.status.equals("no_growth", true) -> "No growth"
                else -> row.status.replace("_", " ").replaceFirstChar { it.uppercase() }.ifBlank { "Culture" }
            }
            val specimenDisplay = row.site.ifBlank { row.specimen }.ifBlank { null }

            HighDensityCard {
                Row(verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) {
                        Text(displayOrganism, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            row.collectionDate.ifBlank { "Date unavailable" },
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                            color = HighDensityOnSurfaceVariant
                        )
                        if (specimenDisplay != null) {
                            Text("Specimen: $specimenDisplay", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    StatusPillBadge(row.status.replace("_", " ").uppercase(), growthBg, growthText)
                }

                if (row.sourceReportName.isNotBlank() && !row.sourceReportName.equals(displayOrganism, true)) {
                    Text("Source: ${row.sourceReportName}", style = MaterialTheme.typography.bodySmall, color = HighDensityMutedLabel)
                }

                if (row.sensitivitySummary.isNotBlank()) {
                    Text("Antibiogram / Sensitivity:", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                    row.sensitivitySummary.split(";").map { it.trim() }.filter { it.isNotBlank() }.forEach { entry ->
                        val color = when {
                            entry.contains("Susceptible", true) || entry.contains("Sensitive", true) -> StatusGreenAccent
                            entry.contains("Resistant", true) -> HighDensityError
                            entry.contains("Intermediate", true) -> StatusAmberAccent
                            else -> HighDensityOnSurface
                        }
                        Text(
                            "• $entry",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                            color = color
                        )
                    }
                } else if (isPositive) {
                    Text(
                        "Sensitivity data not yet available or not present in PDF text.",
                        style = MaterialTheme.typography.bodySmall,
                        color = HighDensityMutedLabel
                    )
                }

                if (row.comment.isNotBlank()) {
                    Text("Notes: ${row.comment}", style = MaterialTheme.typography.bodySmall, color = HighDensityOnSurfaceVariant)
                }
            }
        }
    }
}

@Composable
fun SummaryScreen(
    state: NimsRestUiState,
    onPhysicianNoteChange: (String) -> Unit,
    onDriveSync: () -> Unit,
    onOpenDriveFolder: (String) -> Unit,
    onShareChatGpt: () -> Unit,
    onCopySummary: () -> Unit,
    onCopyJson: () -> Unit,
    onClearResults: () -> Unit,
    modifier: Modifier = Modifier
) {
    val summary: UiSummary? = state.uiSummary
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { SectionTitle("Clinical Summary & Exports", summary?.dateRange ?: "No summary loaded") }

        item {
            HighDensityCard {
                Text("Snapshot", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StatusPillBadge("Reports: ${summary?.sourceReports?.size ?: 0}")
                    StatusPillBadge("Parsed: ${summary?.parsedReportCount ?: 0}", StatusGreenFill, StatusGreenAccent)
                    StatusPillBadge("Cultures: ${summary?.cultures?.size ?: 0}")
                }
                if (state.metadataOnlyCount > 0) {
                    Text(
                        "Metadata-only catalogue rows: ${state.metadataOnlyCount} (no PDF token or numeric values in reportList)",
                        style = MaterialTheme.typography.bodySmall,
                        color = StatusAmberAccent
                    )
                }
            }
        }

        // Primary Drive + ChatGPT Integration Card
        item {
            HighDensityCard(cornerRadius = 22) {
                Text("One-Tap Integrations", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Text(
                    "Save a patient folder (CR_${state.activeCr.ifBlank { "…" }}) with JSON, clinical brief, and PDFs to Google Drive, or send structured JSON directly to ChatGPT.",
                    style = MaterialTheme.typography.bodySmall,
                    color = HighDensityOnSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onDriveSync,
                        enabled = summary != null && state.driveStatus != DriveSyncStatus.UPLOADING,
                        modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("save_drive_button")
                    ) {
                        Icon(Icons.Default.AddToDrive, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (state.driveStatus == DriveSyncStatus.UPLOADING) "Uploading…" else "Save to Drive")
                    }
                    Button(
                        onClick = onShareChatGpt,
                        enabled = summary != null,
                        modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("share_chatgpt_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Send to ChatGPT")
                    }
                }
                if (state.driveResult != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(StatusGreenFill, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            state.driveMessage,
                            color = StatusGreenAccent,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { onOpenDriveFolder(state.driveResult.patientFolderUrl) },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Text("Open")
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(15.dp))
                        }
                    }
                } else if (state.driveStatus == DriveSyncStatus.ERROR) {
                    Text(state.driveMessage, color = HighDensityError, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        item {
            HighDensityCard {
                Text("Interpretation", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                val bullets = summary?.interpretation.orEmpty()
                if (bullets.isEmpty()) {
                    Text("No interpretation available yet.", style = MaterialTheme.typography.bodySmall, color = HighDensityMutedLabel)
                } else {
                    bullets.take(10).forEach {
                        Text("• $it", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        item {
            OutlinedTextField(
                value = state.physicianNote,
                onValueChange = onPhysicianNoteChange,
                label = { Text("Editable Physician Note (included in Drive & ChatGPT export)") },
                modifier = Modifier.fillMaxWidth().testTag("physician_note_input"),
                minLines = 3
            )
        }

        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    OutlinedButton(
                        onClick = onCopySummary,
                        enabled = summary != null,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("copy_summary_button")
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Copy Summary")
                    }
                }
                item {
                    OutlinedButton(
                        onClick = onCopyJson,
                        enabled = summary != null,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("copy_json_button")
                    ) {
                        Text("Copy JSON")
                    }
                }
                item {
                    OutlinedButton(
                        onClick = onClearResults,
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("clear_results_button")
                    ) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Clear")
                    }
                }
            }
        }

        item {
            Text(
                "Auto-parsed clinical summary. Verify all values against original NIMS reports before clinical decisions.",
                color = HighDensityError,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

private fun categorizeLab(parameter: String): String {
    val p = parameter.uppercase()
    return when {
        p.startsWith("HEM") || p.startsWith("HAEM") || p.startsWith("WBC") || p.startsWith("TLC") ||
            p.contains("PLATELET") || p.contains("MCV") || p.contains("MCH") || p.contains("MCHC") ||
            p.contains("NEUTRO") || p.contains("LYMPH") || p.contains("MONOCYTE") ||
            p.contains("EOSINOPHIL") || p.contains("RBC") || p.contains("HCT") || p.contains("PCV") ||
            p.contains("RDW") || p.contains("ESR") || p.contains("HB") -> "CBC / Haematology"
        p.contains("CREATININE") || p.contains("UREA") || p.contains("EGFR") ||
            p.contains("SODIUM") || p.contains("POTASSIUM") || p.contains("CHLORIDE") ||
            p.contains("BICARBONATE") || p.contains("CALCIUM") || p.contains("MAGNESIUM") ||
            p.contains("PHOSPH") -> "Renal & Electrolytes"
        p.contains("BILIRUBIN") || p.contains("ALT") || p.contains("AST") || p.contains("SGOT") ||
            p.contains("SGPT") || p.contains("ALP") || p.contains("GGT") || p.contains("ALBUMIN") ||
            p.contains("TOTAL PROTEIN") || p.contains("LDH") -> "Liver / Hepatic"
        p.contains("CRP") || p.contains("PROCALCITONIN") || p.contains("PCT") || p.contains("FERRITIN") -> "Inflammatory"
        p.contains("PT") || p.contains("INR") || p.contains("APTT") || p.contains("DIMER") -> "Coagulation"
        p.contains("GLUCOSE") || p.contains("HBA1C") || p.contains("TSH") -> "Metabolic / Endocrine"
        else -> "Other Panels"
    }
}

private fun abnormalityPalette(value: Abnormality): Pair<Color, Color> = when (value) {
    Abnormality.HIGH -> StatusAmberFill to StatusAmberAccent
    Abnormality.LOW -> StatusLowBlueFill to StatusLowBlueAccent
    Abnormality.CRITICAL -> Color(0xFFFFDAD6) to HighDensityError
    Abnormality.NORMAL -> StatusGreenFill to StatusGreenAccent
    Abnormality.UNKNOWN -> HighDensitySurfaceMuted to HighDensityOnPrimaryContainer
}
