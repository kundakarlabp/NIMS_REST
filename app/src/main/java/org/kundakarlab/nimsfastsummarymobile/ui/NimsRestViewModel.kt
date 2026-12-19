package org.kundakarlab.nimsfastsummarymobile.ui

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.webkit.CookieManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.kundakarlab.nimsfastsummarymobile.AppState
import org.kundakarlab.nimsfastsummarymobile.FetchPhase
import org.kundakarlab.nimsfastsummarymobile.SecureSettings
import org.kundakarlab.nimsfastsummarymobile.data.drive.DriveAuthOutcome
import org.kundakarlab.nimsfastsummarymobile.data.drive.GoogleDriveSyncClient
import org.kundakarlab.nimsfastsummarymobile.data.export.ChatGptExportBundle
import org.kundakarlab.nimsfastsummarymobile.data.export.ChatGptExportBuilder
import org.kundakarlab.nimsfastsummarymobile.data.pdf.PdfBoxAndroidTextExtractor
import org.kundakarlab.nimsfastsummarymobile.data.processing.LocalSummaryBuilder
import org.kundakarlab.nimsfastsummarymobile.data.rest.AuthenticationRequiredException
import org.kundakarlab.nimsfastsummarymobile.data.rest.IdentityMismatchException
import org.kundakarlab.nimsfastsummarymobile.data.rest.NimsRestRepository
import org.kundakarlab.nimsfastsummarymobile.domain.model.SummaryMode
import org.kundakarlab.nimsfastsummarymobile.security.SafeLogBuffer
import org.kundakarlab.nimsfastsummarymobile.ui.formatters.ClinicalSummaryFormatter
import org.kundakarlab.nimsfastsummarymobile.ui.mappers.SummaryJsonMapper
import org.kundakarlab.nimsfastsummarymobile.ui.models.UiSummary
import org.kundakarlab.nimsfastsummarymobile.ui.state.DriveSyncStatus
import org.kundakarlab.nimsfastsummarymobile.ui.state.LogTone
import org.kundakarlab.nimsfastsummarymobile.ui.state.NimsRestUiState
import org.kundakarlab.nimsfastsummarymobile.ui.state.PipelineLogEntry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class NimsRestViewModel(application: Application) : AndroidViewModel(application) {
    private val settings = SecureSettings(application)
    private val safeLogBuffer = SafeLogBuffer()
    private val summaryBuilder = LocalSummaryBuilder()
    private val driveClient = GoogleDriveSyncClient()

    private val repository = NimsRestRepository(
        pdfExtractor = PdfBoxAndroidTextExtractor(application),
        cookieProvider = { url -> runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull() },
        cookieSaver = { url, setCookies ->
            runCatching {
                val cm = CookieManager.getInstance()
                setCookies.forEach { cookie -> cm.setCookie(url, cookie) }
                cm.flush()
            }
        }
    )

    private val _uiState = MutableStateFlow(NimsRestUiState())
    val uiState: StateFlow<NimsRestUiState> = _uiState.asStateFlow()

    private var fetchJob: Job? = null
    private var logCounter = 0L

    init {
        val lastCr = settings.lastCrNo()
        val recent = settings.recentCrs()
        val hosCode = settings.hospitalCode()
        val note = settings.physicianNote()
        val savedJson = settings.lastSummaryJson()
        val restoredSummary = if (savedJson.isNotBlank()) {
            runCatching { SummaryJsonMapper.parseSummaryJsonToUiSummary(JSONObject(savedJson), note) }.getOrNull()
        } else null

        _uiState.update {
            it.copy(
                crInput = lastCr,
                hosCode = hosCode,
                recentCrs = recent,
                physicianNote = note,
                rawSummaryJson = savedJson,
                uiSummary = restoredSummary,
                activeCr = if (restoredSummary != null) lastCr else "",
                statusHeadline = if (restoredSummary != null) "Cached Summary" else "NIMS REST Ready",
                statusMessage = if (restoredSummary != null) {
                    "Loaded last encrypted summary. Enter CR and tap Fetch Results for fresh REST data."
                } else {
                    "Enter a 15-digit CR number to fetch NIMS REST reportList without login."
                },
                appState = if (restoredSummary != null) AppState.SUMMARY_READY else AppState.HELPER_READY,
                fetchPhase = if (restoredSummary != null) FetchPhase.READY else FetchPhase.IDLE
            )
        }
        appendLog("REST Engine Initialized", "Direct HBIMS endpoint configured (hosCode=$hosCode)", LogTone.INFO)
    }

    fun onCrInputChange(value: String) {
        val digitsOnly = value.filter(Char::isDigit).take(15)
        _uiState.update { it.copy(crInput = digitsOnly) }
    }

    fun onSelectRecentCr(cr: String) {
        _uiState.update { it.copy(crInput = cr.filter(Char::isDigit).take(15)) }
    }

    fun onSelectTab(tabIndex: Int) {
        _uiState.update { it.copy(selectedTab = tabIndex) }
    }

    fun onOpenSettings() {
        _uiState.update { it.copy(showSettingsDialog = true) }
    }

    fun onDismissSettings() {
        _uiState.update { it.copy(showSettingsDialog = false) }
    }

    fun onOpenLoginPortal() {
        _uiState.update { it.copy(showLoginPortalSheet = true) }
    }

    fun onDismissLoginPortal(reFetchAfterLogin: Boolean = false) {
        _uiState.update { it.copy(showLoginPortalSheet = false) }
        if (reFetchAfterLogin && _uiState.value.crInput.length == 15) {
            appendLog("NIMS Portal Session", "WebView cookies synced; retrying REST + PDF fetch", LogTone.INFO)
            fetchResults()
        }
    }

    fun onSaveHospitalCode(hosCode: String) {
        val clean = hosCode.filter(Char::isDigit).take(10).ifBlank { "33101" }
        settings.saveHospitalCode(clean)
        _uiState.update { it.copy(hosCode = clean, showSettingsDialog = false, snackbarMessage = "Hospital code set to $clean") }
        appendLog("Hospital Code Updated", "Target hosCode=$clean", LogTone.INFO)
    }

    fun onPhysicianNoteChange(note: String) {
        physicianNoteSafeUpdate(note)
    }

    private fun physicianNoteSafeUpdate(note: String) {
        settings.savePhysicianNote(note)
        _uiState.update { state ->
            state.copy(
                physicianNote = note,
                uiSummary = state.uiSummary?.copy(editableNote = note)
            )
        }
    }

    fun onConsumeSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun fetchResults() {
        val cr = _uiState.value.crInput.filter(Char::isDigit)
        if (!Regex("""\d{15}""").matches(cr)) {
            _uiState.update {
                it.copy(
                    appState = AppState.ERROR,
                    fetchPhase = FetchPhase.ERROR,
                    statusHeadline = "Invalid CR",
                    statusMessage = "Enter a valid 15-digit NIMS CR number (e.g. 331012600686532).",
                    snackbarMessage = "CR number must be exactly 15 digits."
                )
            }
            return
        }

        val hosCode = _uiState.value.hosCode
        fetchJob?.cancel()

        // Fail-closed: clear previous patient's results before starting a fresh CR query
        _uiState.update {
            it.copy(
                isFetching = true,
                activeCr = cr,
                appState = AppState.FETCHING,
                fetchPhase = FetchPhase.FETCHING_REST,
                progressPercent = 18,
                statusHeadline = "Querying REST",
                statusMessage = "Calling invService/reportList for CR ${maskCr(cr)} (hosCode=$hosCode)…",
                uiSummary = null,
                rawSummaryJson = "",
                catalogue = emptyList(),
                downloadedPdfs = emptyList(),
                metadataOnlyCount = 0,
                pdfAuthRequiredCount = 0,
                driveStatus = DriveSyncStatus.IDLE,
                driveResult = null,
                driveMessage = "Ready to sync CR_$cr after fetch"
            )
        }
        appendLog("REST Query Started", "hosCode=$hosCode · 15-digit CR validated", LogTone.INFO)

        fetchJob = viewModelScope.launch {
            try {
                val bundle = repository.fetchByCr(cr, hosCode) { stage, completed, total ->
                    val pct = if (total > 0) (25 + (completed * 55 / total)).coerceIn(25, 85) else 45
                    _uiState.update {
                        it.copy(
                            fetchPhase = FetchPhase.FETCHING_PDFS,
                            progressPercent = pct,
                            statusHeadline = "Fetching PDFs",
                            statusMessage = stage
                        )
                    }
                }

                _uiState.update {
                    it.copy(
                        fetchPhase = FetchPhase.PARSING,
                        progressPercent = 90,
                        statusHeadline = "Summarizing",
                        statusMessage = "Building clinical trends and culture antibiograms…"
                    )
                }

                val summary = withContext(Dispatchers.Default) {
                    summaryBuilder.build(bundle.parsedReports, SummaryMode.FULL)
                }
                val json = (summary.helperJson ?: JSONObject())
                    .put("patient_cr", bundle.crNo)
                    .put("hospital_code", bundle.hosCode)
                    .put("cr_confirmed_by_response", bundle.crConfirmedByResponse)

                val jsonString = json.toString()
                settings.saveCrLookup(cr)
                settings.saveLastSummaryJson(jsonString)

                val uiSummary = SummaryJsonMapper.parseSummaryJsonToUiSummary(json, _uiState.value.physicianNote)
                val recent = settings.recentCrs()

                val headline = when {
                    bundle.catalogue.isEmpty() -> "0 Reports"
                    uiSummary.labTrends.isNotEmpty() || uiSummary.cultures.isNotEmpty() ->
                        "${uiSummary.parsedReportCount}/${bundle.catalogue.size} Parsed"
                    else -> "${bundle.catalogue.size} Catalogue Rows"
                }

                val summaryMsg = buildString {
                    append("REST returned ${bundle.catalogue.size} report(s)")
                    if (bundle.downloadedPdfs.isNotEmpty()) append(", ${bundle.downloadedPdfs.size} PDF(s) parsed")
                    if (bundle.metadataOnlyCount > 0) append(", ${bundle.metadataOnlyCount} metadata-only")
                    if (bundle.pdfAuthRequiredCount > 0) append(" (${bundle.pdfAuthRequiredCount} need NIMS login)")
                    append(".")
                }

                _uiState.update {
                    it.copy(
                        isFetching = false,
                        appState = AppState.SUMMARY_READY,
                        fetchPhase = FetchPhase.READY,
                        progressPercent = 100,
                        recentCrs = recent,
                        crConfirmedInResponse = bundle.crConfirmedByResponse,
                        catalogue = bundle.catalogue,
                        downloadedPdfs = bundle.downloadedPdfs,
                        metadataOnlyCount = bundle.metadataOnlyCount,
                        pdfAuthRequiredCount = bundle.pdfAuthRequiredCount,
                        uiSummary = uiSummary,
                        rawSummaryJson = jsonString,
                        diagnosticsSnapshot = bundle.diagnosticsSnapshot,
                        statusHeadline = headline,
                        statusMessage = summaryMsg,
                        driveMessage = if (bundle.downloadedPdfs.isNotEmpty()) {
                            "Upload JSON, prompt & ${bundle.downloadedPdfs.size} PDF(s)"
                        } else {
                            "Upload CR JSON & prompt to Drive"
                        }
                    )
                }

                appendLog(
                    "REST Catalogue Received",
                    "rows=${bundle.catalogue.size}, pdfs=${bundle.downloadedPdfs.size}, metaOnly=${bundle.metadataOnlyCount}",
                    if (bundle.catalogue.isNotEmpty()) LogTone.SUCCESS else LogTone.WARNING
                )
                bundle.warnings.forEach { warn ->
                    appendLog("REST Notice", warn, LogTone.WARNING)
                }
            } catch (cancelled: CancellationException) {
                _uiState.update {
                    it.copy(
                        isFetching = false,
                        appState = AppState.HELPER_READY,
                        fetchPhase = FetchPhase.IDLE,
                        progressPercent = 100,
                        statusHeadline = "Cancelled",
                        statusMessage = "REST fetch cancelled."
                    )
                }
                appendLog("Fetch Cancelled", "User stopped active REST request", LogTone.WARNING)
                throw cancelled
            } catch (authErr: AuthenticationRequiredException) {
                _uiState.update {
                    it.copy(
                        isFetching = false,
                        appState = AppState.NIMS_LOGIN,
                        fetchPhase = FetchPhase.ERROR,
                        progressPercent = 100,
                        statusHeadline = "Login Required",
                        statusMessage = authErr.message ?: "Tap NIMS REST badge to sign in optionally."
                    )
                }
                appendLog("Session Gate Detected", authErr.message ?: "Authentication required", LogTone.WARNING)
            } catch (identityErr: IdentityMismatchException) {
                _uiState.update {
                    it.copy(
                        isFetching = false,
                        appState = AppState.ERROR,
                        fetchPhase = FetchPhase.ERROR,
                        progressPercent = 100,
                        uiSummary = null,
                        rawSummaryJson = "",
                        statusHeadline = "CR Mismatch Blocked",
                        statusMessage = identityErr.message ?: "Blocked mismatched patient data."
                    )
                }
                appendLog("Identity Safety Block", identityErr.message ?: "CR mismatch", LogTone.ERROR)
            } catch (err: Exception) {
                _uiState.update {
                    it.copy(
                        isFetching = false,
                        appState = AppState.ERROR,
                        fetchPhase = FetchPhase.ERROR,
                        progressPercent = 100,
                        statusHeadline = "Fetch Failed",
                        statusMessage = err.message ?: "Unable to fetch NIMS REST results."
                    )
                }
                appendLog("REST Error", err.message ?: "Request failed", LogTone.ERROR)
            }
        }
    }

    fun cancelFetch() {
        fetchJob?.cancel()
    }

    fun buildChatGptBundleForShare(): ChatGptExportBundle? {
        val state = _uiState.value
        if (state.isFetching || state.activeCr.isBlank() || state.crInput != state.activeCr) return null
        return buildChatGptBundle()
    }

    fun buildChatGptBundle(): ChatGptExportBundle? {
        val state = _uiState.value
        val summary = state.uiSummary ?: return null
        val cr = state.activeCr.ifBlank { state.crInput }.ifBlank { "unknown" }
        return ChatGptExportBuilder.build(
            crNo = cr,
            hosCode = state.hosCode,
            summary = summary,
            crConfirmedByResponse = state.crConfirmedInResponse,
            pdfFetchedCount = state.downloadedPdfs.size,
            metadataOnlyCount = state.metadataOnlyCount
        )
    }

    fun buildCleanSummaryText(): String {
        val summary = _uiState.value.uiSummary ?: UiSummary()
        return ClinicalSummaryFormatter.cleanText(summary.copy(editableNote = _uiState.value.physicianNote))
    }

    fun syncToGoogleDrive(
        activity: Activity,
        onConsentRequired: (android.app.PendingIntent) -> Unit
    ) {
        val state = _uiState.value
        if (state.uiSummary == null) {
            _uiState.update { it.copy(snackbarMessage = "Fetch CR results first before syncing to Drive.") }
            return
        }
        val cr = state.activeCr.ifBlank { state.crInput }.filter(Char::isDigit)
        if (cr.length != 15) {
            _uiState.update { it.copy(snackbarMessage = "Valid 15-digit CR required for Drive patient folder.") }
            return
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    driveStatus = DriveSyncStatus.AUTHORIZING,
                    driveMessage = "Authorizing Google Drive (drive.file)…"
                )
            }
            try {
                when (val outcome = driveClient.requestDriveAccessToken(activity)) {
                    is DriveAuthOutcome.NeedsConsent -> {
                        appendLog("Google Drive Consent", "Prompting user to authorize drive.file scope", LogTone.INFO)
                        onConsentRequired(outcome.pendingIntent)
                    }
                    is DriveAuthOutcome.Authorized -> {
                        performDriveUpload(outcome.accessToken, cr)
                    }
                }
            } catch (e: Exception) {
                val msg = e.message ?: "Google Drive authorization failed."
                _uiState.update {
                    it.copy(
                        driveStatus = DriveSyncStatus.ERROR,
                        driveMessage = msg,
                        snackbarMessage = msg
                    )
                }
                appendLog("Google Drive Error", msg, LogTone.ERROR)
            }
        }
    }

    fun completeGoogleDriveConsent(activity: Activity, resultData: Intent?) {
        viewModelScope.launch {
            try {
                val token = driveClient.extractAccessTokenFromIntent(activity, resultData)
                if (token.isNullOrBlank()) {
                    _uiState.update {
                        it.copy(
                            driveStatus = DriveSyncStatus.ERROR,
                            driveMessage = "Drive authorization cancelled or token unavailable."
                        )
                    }
                    return@launch
                }
                val cr = _uiState.value.activeCr.ifBlank { _uiState.value.crInput }.filter(Char::isDigit)
                performDriveUpload(token, cr)
            } catch (e: Exception) {
                val msg = e.message ?: "Google Drive consent failed."
                _uiState.update {
                    it.copy(
                        driveStatus = DriveSyncStatus.ERROR,
                        driveMessage = msg,
                        snackbarMessage = msg
                    )
                }
                appendLog("Google Drive Error", msg, LogTone.ERROR)
            }
        }
    }

    private suspend fun performDriveUpload(accessToken: String, cr: String) {
        val chatGptBrief = buildChatGptBundle()?.promptWithJson ?: buildCleanSummaryText()
        val jsonPayload = _uiState.value.rawSummaryJson.ifBlank { "{}" }
        val pdfs = _uiState.value.downloadedPdfs

        try {
            val result = driveClient.uploadPatientBundle(
                accessToken = accessToken,
                crNo = cr,
                summaryJson = jsonPayload,
                chatGptBrief = chatGptBrief,
                pdfs = pdfs
            ) { step, _, _ ->
                _uiState.update {
                    it.copy(
                        driveStatus = DriveSyncStatus.UPLOADING,
                        driveMessage = step
                    )
                }
            }
            _uiState.update {
                it.copy(
                    driveStatus = DriveSyncStatus.SYNCED,
                    driveResult = result,
                    driveMessage = "Synced ${result.uploadedFiles.size} file(s) to NIMS_REST/${result.patientFolderName}",
                    snackbarMessage = "Saved ${result.uploadedFiles.size} file(s) to Google Drive/${result.patientFolderName}"
                )
            }
            appendLog(
                "Google Drive Synced",
                "Folder NIMS_REST/${result.patientFolderName} · ${result.uploadedFiles.size} file(s)",
                LogTone.SUCCESS
            )
        } catch (e: Exception) {
            val msg = e.message ?: "Google Drive upload failed."
            _uiState.update {
                it.copy(
                    driveStatus = DriveSyncStatus.ERROR,
                    driveMessage = msg,
                    snackbarMessage = msg
                )
            }
            appendLog("Drive Upload Failed", msg, LogTone.ERROR)
        }
    }

    fun clearResults() {
        fetchJob?.cancel()
        settings.clearResults()
        settings.clearPhysicianNote()
        _uiState.update {
            it.copy(
                uiSummary = null,
                rawSummaryJson = "",
                physicianNote = "",
                catalogue = emptyList(),
                downloadedPdfs = emptyList(),
                metadataOnlyCount = 0,
                pdfAuthRequiredCount = 0,
                driveStatus = DriveSyncStatus.IDLE,
                driveResult = null,
                driveMessage = "Save CR folder to Google Drive",
                appState = AppState.HELPER_READY,
                fetchPhase = FetchPhase.IDLE,
                statusHeadline = "Cleared",
                statusMessage = "Local summary and clinical cache cleared.",
                snackbarMessage = "Results cleared."
            )
        }
        appendLog("Clinical Cache Cleared", "Encrypted summary & notes removed", LogTone.INFO)
    }

    fun clearAllStoredData() {
        clearResults()
        settings.clearAllLocalData()
        _uiState.update {
            it.copy(
                crInput = "",
                recentCrs = emptyList(),
                showSettingsDialog = false,
                snackbarMessage = "All local CR history and cached data cleared."
            )
        }
    }

    fun showMessage(msg: String) {
        _uiState.update { it.copy(snackbarMessage = msg) }
    }

    fun fullDiagnosticsText(): String = buildString {
        if (_uiState.value.diagnosticsSnapshot.isNotBlank()) {
            appendLine("=== NIMS REST Diagnostics ===")
            appendLine(_uiState.value.diagnosticsSnapshot)
            appendLine()
        }
        appendLine("=== Pipeline Logs ===")
        append(safeLogBuffer.fullText())
    }

    private fun appendLog(title: String, detail: String, tone: LogTone) {
        safeLogBuffer.add("$title: $detail")
        val time = SimpleDateFormat("hh:mm a", Locale.US).format(Date())
        val entry = PipelineLogEntry(
            id = ++logCounter,
            title = title,
            detail = detail,
            timestamp = time,
            tone = tone
        )
        _uiState.update { state ->
            state.copy(pipelineLogs = (listOf(entry) + state.pipelineLogs).take(30))
        }
    }

    private fun maskCr(cr: String): String =
        if (cr.length >= 8) "${cr.take(5)}•••••${cr.takeLast(4)}" else "••••••••"
}
