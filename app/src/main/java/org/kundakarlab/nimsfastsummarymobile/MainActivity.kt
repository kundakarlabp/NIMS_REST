package org.kundakarlab.nimsfastsummarymobile

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Science
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.theme.HighDensityCanvas
import com.example.ui.theme.HighDensityOnPrimaryContainer
import com.example.ui.theme.HighDensityOnSurface
import com.example.ui.theme.HighDensityOnSurfaceVariant
import com.example.ui.theme.HighDensityPrimary
import com.example.ui.theme.HighDensityPrimaryContainer
import com.example.ui.theme.HighDensitySurface
import com.example.ui.theme.HighDensityTheme
import org.kundakarlab.nimsfastsummarymobile.data.export.ChatGptExportBuilder
import org.kundakarlab.nimsfastsummarymobile.data.export.ChatGptExportBundle
import org.kundakarlab.nimsfastsummarymobile.ui.NimsRestViewModel
import org.kundakarlab.nimsfastsummarymobile.ui.screens.CulturesScreen
import org.kundakarlab.nimsfastsummarymobile.ui.screens.HighDensityHeader
import org.kundakarlab.nimsfastsummarymobile.ui.screens.NimsLoginPortalDialog
import org.kundakarlab.nimsfastsummarymobile.ui.screens.ReportsScreen
import org.kundakarlab.nimsfastsummarymobile.ui.screens.RestDashboardScreen
import org.kundakarlab.nimsfastsummarymobile.ui.screens.SettingsAndDiagnosticsDialog
import org.kundakarlab.nimsfastsummarymobile.ui.screens.SummaryScreen
import org.kundakarlab.nimsfastsummarymobile.ui.screens.TrendsScreen

private data class NavTabItem(
    val index: Int,
    val label: String,
    val icon: ImageVector,
    val contentDescription: String,
    val tag: String
)

private val NIMS_NAV_TABS = listOf(
    NavTabItem(0, "REST", Icons.Default.CloudDownload, "NIMS REST Lookup", "nav_tab_rest"),
    NavTabItem(1, "Reports", Icons.AutoMirrored.Filled.List, "Source Reports", "nav_tab_reports"),
    NavTabItem(2, "Trends", Icons.AutoMirrored.Filled.TrendingUp, "Lab Trends", "nav_tab_trends"),
    NavTabItem(3, "Cultures", Icons.Default.Science, "Microbiology Cultures", "nav_tab_cultures"),
    NavTabItem(4, "Summary", Icons.Default.Description, "Clinical Summary and Exports", "nav_tab_summary")
)

class MainActivity : ComponentActivity() {
    private val viewModel: NimsRestViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            HighDensityTheme {
                NimsRestApp(viewModel = viewModel, activity = this)
            }
        }
    }
}

@Composable
private fun NimsRestApp(
    viewModel: NimsRestViewModel,
    activity: Activity
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val driveConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.completeGoogleDriveConsent(activity, result.data)
        } else {
            viewModel.showMessage("Google Drive authorization was cancelled.")
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        val message = state.snackbarMessage
        if (!message.isNullOrBlank()) {
            snackbarHostState.showSnackbar(message)
            viewModel.onConsumeSnackbar()
        }
    }

    BackHandler(enabled = state.showSettingsDialog) {
        viewModel.onDismissSettings()
    }
    BackHandler(enabled = state.showLoginPortalSheet) {
        viewModel.onDismissLoginPortal(false)
    }
    BackHandler(enabled = !state.showSettingsDialog && !state.showLoginPortalSheet && state.selectedTab != 0) {
        viewModel.onSelectTab(0)
    }

    val triggerDriveSync: () -> Unit = {
        viewModel.syncToGoogleDrive(activity) { pendingIntent ->
            driveConsentLauncher.launch(IntentSenderRequest.Builder(pendingIntent).build())
        }
    }

    var sharePreview by remember(state.uiSummary, state.crInput) { mutableStateOf<ChatGptExportBundle?>(null) }
    var clinicalQuestion by remember(sharePreview) { mutableStateOf("") }
    val triggerShareChatGpt: () -> Unit = {
        val bundle = viewModel.buildChatGptBundleForShare()
        if (bundle == null) {
            viewModel.showMessage("Fetch results for the CR shown before sharing to ChatGPT.")
        } else {
            sharePreview = bundle
        }
    }

    sharePreview?.let { bundle ->
        val preview = ChatGptExportBuilder.withQuestion(bundle, clinicalQuestion)
        AlertDialog(
            onDismissRequest = { sharePreview = null },
            title = { Text("Review before opening ChatGPT") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Includes the CR and clinical details. Continue only in an approved ChatGPT conversation.")
                    OutlinedTextField(
                        value = clinicalQuestion,
                        onValueChange = { clinicalQuestion = it.take(500) },
                        label = { Text("Question (optional)") },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                    )
                    Text(preview.promptWithJson, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.showMessage(ChatGptExportBuilder.shareToChatGpt(context, preview))
                }) { Text("Open ChatGPT") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { sharePreview = null }) { Text("Cancel") }
                    TextButton(onClick = {
                        ChatGptExportBuilder.copyReviewedPrompt(context, preview)
                        sharePreview = null
                        viewModel.showMessage("Copied. Paste into your approved ChatGPT conversation.")
                    }) { Text("Copy") }
                }
            }
        )
    }

    val openDriveFolder: (String) -> Unit = { url ->
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            viewModel.showMessage("Unable to open Google Drive link on this device.")
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(HighDensityCanvas)
    ) {
        val useNavigationRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = HighDensityCanvas,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useNavigationRail) {
                    Surface(
                        color = HighDensitySurface,
                        shadowElevation = 2.dp
                    ) {
                        NavigationBar(
                            containerColor = HighDensitySurface,
                            tonalElevation = 0.dp,
                            modifier = Modifier.navigationBarsPadding()
                        ) {
                            NIMS_NAV_TABS.forEach { tab ->
                                val selected = state.selectedTab == tab.index
                                val itemColors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = HighDensityOnPrimaryContainer,
                                    selectedTextColor = HighDensityPrimary,
                                    indicatorColor = HighDensityPrimaryContainer,
                                    unselectedIconColor = HighDensityOnSurfaceVariant,
                                    unselectedTextColor = HighDensityOnSurfaceVariant
                                )
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { viewModel.onSelectTab(tab.index) },
                                    icon = { Icon(tab.icon, contentDescription = tab.contentDescription) },
                                    label = {
                                        Text(
                                            text = tab.label,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    },
                                    colors = itemColors,
                                    modifier = Modifier.testTag(tab.tag)
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavigationRail) {
                    NavigationRail(
                        containerColor = HighDensitySurface,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        NIMS_NAV_TABS.forEach { tab ->
                            val selected = state.selectedTab == tab.index
                            NavigationRailItem(
                                selected = selected,
                                onClick = { viewModel.onSelectTab(tab.index) },
                                icon = { Icon(tab.icon, contentDescription = tab.contentDescription) },
                                label = {
                                    Text(
                                        text = tab.label,
                                        maxLines = 1,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = HighDensityOnPrimaryContainer,
                                    selectedTextColor = HighDensityPrimary,
                                    indicatorColor = HighDensityPrimaryContainer,
                                    unselectedIconColor = HighDensityOnSurfaceVariant,
                                    unselectedTextColor = HighDensityOnSurfaceVariant
                                ),
                                modifier = Modifier.testTag(tab.tag)
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxHeight()
                            .widthIn(max = 840.dp)
                            .fillMaxWidth()
                    ) {
                        HighDensityHeader(
                            hosCode = state.hosCode,
                            onNimsBadgeClick = viewModel::onOpenLoginPortal,
                            onSettingsClick = viewModel::onOpenSettings
                        )

                        when (state.selectedTab) {
                            0 -> RestDashboardScreen(
                                state = state,
                                onCrChange = viewModel::onCrInputChange,
                                onSelectRecentCr = viewModel::onSelectRecentCr,
                                onFetchResults = viewModel::fetchResults,
                                onCancelFetch = viewModel::cancelFetch,
                                onDriveSync = triggerDriveSync,
                                onShareChatGpt = triggerShareChatGpt,
                                onOpenLoginPortal = viewModel::onOpenLoginPortal,
                                onCopyLogs = {
                                    copyToClipboard(context, "NIMS REST Diagnostics", viewModel.fullDiagnosticsText())
                                    viewModel.showMessage("PHI-free REST diagnostics copied.")
                                },
                                modifier = Modifier.weight(1f).fillMaxWidth()
                            )

                            1 -> ReportsScreen(
                                reports = state.uiSummary?.sourceReports.orEmpty(),
                                metadataOnlyCount = state.metadataOnlyCount,
                                modifier = Modifier.weight(1f).fillMaxWidth()
                            )

                            2 -> TrendsScreen(
                                rows = state.uiSummary?.labTrends.orEmpty(),
                                modifier = Modifier.weight(1f).fillMaxWidth()
                            )

                            3 -> CulturesScreen(
                                rows = state.uiSummary?.cultures.orEmpty(),
                                modifier = Modifier.weight(1f).fillMaxWidth()
                            )

                            4 -> SummaryScreen(
                                state = state,
                                onPhysicianNoteChange = viewModel::onPhysicianNoteChange,
                                onDriveSync = triggerDriveSync,
                                onOpenDriveFolder = openDriveFolder,
                                onShareChatGpt = triggerShareChatGpt,
                                onCopySummary = {
                                    copyToClipboard(context, "NIMS Clinical Summary", viewModel.buildCleanSummaryText())
                                    viewModel.showMessage("Clinical summary copied.")
                                },
                                onCopyJson = {
                                    val json = viewModel.buildChatGptBundle()?.structuredJson?.toString(2)
                                        ?: state.rawSummaryJson
                                    copyToClipboard(context, "NIMS REST JSON", json)
                                    viewModel.showMessage("Structured JSON copied.")
                                },
                                onClearResults = viewModel::clearResults,
                                modifier = Modifier.weight(1f).fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }
    }

    if (state.showSettingsDialog) {
        SettingsAndDiagnosticsDialog(
            hosCode = state.hosCode,
            diagnosticsSnapshot = state.diagnosticsSnapshot,
            onSaveHosCode = viewModel::onSaveHospitalCode,
            onCopyDiagnostics = {
                copyToClipboard(context, "NIMS REST Diagnostics", viewModel.fullDiagnosticsText())
                viewModel.showMessage("PHI-free diagnostics copied.")
            },
            onClearAllLocalData = viewModel::clearAllStoredData,
            onDismiss = viewModel::onDismissSettings
        )
    }

    if (state.showLoginPortalSheet) {
        NimsLoginPortalDialog(
            onDismiss = { reFetchAfterLogin ->
                viewModel.onDismissLoginPortal(reFetchAfterLogin)
            }
        )
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}
