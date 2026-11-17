package org.kundakarlab.nimsfastsummarymobile.ui.state

import org.kundakarlab.nimsfastsummarymobile.AppState
import org.kundakarlab.nimsfastsummarymobile.FetchPhase
import org.kundakarlab.nimsfastsummarymobile.data.drive.DriveSyncResult
import org.kundakarlab.nimsfastsummarymobile.data.rest.DownloadedReportPdf
import org.kundakarlab.nimsfastsummarymobile.data.rest.NimsUrls
import org.kundakarlab.nimsfastsummarymobile.data.rest.RestReportRef
import org.kundakarlab.nimsfastsummarymobile.ui.models.UiSummary

enum class DriveSyncStatus {
    IDLE,
    AUTHORIZING,
    UPLOADING,
    SYNCED,
    ERROR
}

data class PipelineLogEntry(
    val id: Long,
    val title: String,
    val detail: String,
    val timestamp: String,
    val tone: LogTone
)

enum class LogTone {
    SUCCESS,
    INFO,
    WARNING,
    ERROR
}

data class NimsRestUiState(
    val crInput: String = "",
    val hosCode: String = NimsUrls.DEFAULT_HOSPITAL_CODE,
    val recentCrs: List<String> = emptyList(),
    val appState: AppState = AppState.HELPER_READY,
    val fetchPhase: FetchPhase = FetchPhase.IDLE,
    val statusHeadline: String = "Enter 15-digit CR",
    val statusMessage: String = "Fetch NIMS results via REST without login, then sync to Drive or ChatGPT.",
    val progressPercent: Int = 100,
    val isFetching: Boolean = false,
    val selectedTab: Int = 0,
    val activeCr: String = "",
    val crConfirmedInResponse: Boolean = false,
    val catalogue: List<RestReportRef> = emptyList(),
    val downloadedPdfs: List<DownloadedReportPdf> = emptyList(),
    val metadataOnlyCount: Int = 0,
    val pdfAuthRequiredCount: Int = 0,
    val uiSummary: UiSummary? = null,
    val rawSummaryJson: String = "",
    val physicianNote: String = "",
    val diagnosticsSnapshot: String = "",
    val pipelineLogs: List<PipelineLogEntry> = emptyList(),
    val driveStatus: DriveSyncStatus = DriveSyncStatus.IDLE,
    val driveMessage: String = "Save CR folder to Google Drive",
    val driveResult: DriveSyncResult? = null,
    val showSettingsDialog: Boolean = false,
    val showLoginPortalSheet: Boolean = false,
    val snackbarMessage: String? = null
)
