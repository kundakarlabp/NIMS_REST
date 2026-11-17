package org.kundakarlab.nimsfastsummarymobile.data.rest

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.kundakarlab.nimsfastsummarymobile.ReportResponseClassifier
import org.kundakarlab.nimsfastsummarymobile.SafeUrl
import org.kundakarlab.nimsfastsummarymobile.data.pdf.PdfBoxAndroidTextExtractor
import org.kundakarlab.nimsfastsummarymobile.data.pdf.PdfExtractionResult
import org.kundakarlab.nimsfastsummarymobile.data.pdf.PdfTextExtractor
import org.kundakarlab.nimsfastsummarymobile.data.processing.LocalTextReportProcessor
import org.kundakarlab.nimsfastsummarymobile.data.processing.OnDeviceReportProcessor
import org.kundakarlab.nimsfastsummarymobile.domain.model.ParsedReport
import org.kundakarlab.nimsfastsummarymobile.domain.model.ReportInput
import org.kundakarlab.nimsfastsummarymobile.domain.processing.ProcessingResult
import org.kundakarlab.nimsfastsummarymobile.security.NimsUrlPolicy
import java.util.concurrent.TimeUnit

class NimsRestRepository(
    private val pdfExtractor: PdfTextExtractor,
    private val textProcessor: LocalTextReportProcessor = LocalTextReportProcessor(),
    private val cookieProvider: (String) -> String? = { null },
    private val cookieSaver: (String, List<String>) -> Unit = { _, _ -> },
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .addNetworkInterceptor(NimsHttpSessionInterceptor(cookieProvider, cookieSaver))
        .build()
) {
    private val onDeviceProcessor = OnDeviceReportProcessor(textProcessor, pdfExtractor)
    private val crInTextRegex = Regex("""(?i)(?:CR\s*(?:No|Number|#)?|patCrNo)\s*[:=\-]?\s*(\d{15})""")

    suspend fun fetchByCr(
        crNo: String,
        hosCode: String = NimsUrls.DEFAULT_HOSPITAL_CODE,
        onProgress: (stage: String, completed: Int, total: Int) -> Unit = { _, _, _ -> }
    ): RestFetchBundle = withContext(Dispatchers.IO) {
        val cleanCr = crNo.filter(Char::isDigit)
        require(Regex("""\d{15}""").matches(cleanCr)) { "Enter a valid 15-digit NIMS CR number." }
        val cleanHos = hosCode.trim().ifBlank { NimsUrls.DEFAULT_HOSPITAL_CODE }
        require(Regex("""\d{3,10}""").matches(cleanHos)) { "Hospital code must be 3–10 digits (default 33101)." }

        RestReportDiagnostics.reset()
        RestReportDiagnostics.stage("requesting_reportList")
        onProgress("Querying NIMS REST reportList…", 0, 1)

        val apiUrl = NimsUrls.REPORT_LIST_API.toHttpUrl().newBuilder()
            .addQueryParameter("crNo", cleanCr)
            .addQueryParameter("hosCode", cleanHos)
            .build()

        val startedNs = System.nanoTime()
        val rawBody: String
        val responseType: String
        client.newCall(
            Request.Builder()
                .url(apiUrl)
                .header("Accept", "application/json,text/plain,*/*")
                .get()
                .build()
        ).execute().use { response ->
            val responseHost = response.request.url.host.lowercase()
            if (responseHost !in NimsUrls.HOSTS) {
                throw IllegalStateException("REST response redirected off NIMS hosts.")
            }
            rawBody = response.body?.string().orEmpty()
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
            responseType = response.header("Content-Type").orEmpty().substringBefore(';').take(60)
            RestReportDiagnostics.status(response.code, rawBody.toByteArray(Charsets.UTF_8).size, elapsedMs, responseType)

            if (isAuthPage(response.code, response.request.url.toString(), rawBody)) {
                RestReportDiagnostics.stage("authentication_required")
                throw AuthenticationRequiredException("NIMS reportList requested login/session cookies. Tap the NIMS badge in the header to sign in optionally.")
            }
            if (!response.isSuccessful) {
                RestReportDiagnostics.stage("http_error_${response.code}")
                throw IllegalStateException("NIMS reportList returned HTTP ${response.code}.")
            }
        }

        val payload: Any = try {
            val trimmed = rawBody.trimStart()
            if (trimmed.startsWith("[")) JSONArray(trimmed) else JSONObject(trimmed)
        } catch (e: Exception) {
            RestReportDiagnostics.stage("not_json")
            throw IllegalStateException("NIMS reportList returned non-JSON content ($responseType).", e)
        }

        RestReportDiagnostics.inspect(payload, cleanCr)
        val catalogue = NimsRestPayloadParser.parseRest(payload, cleanCr)
        val crConfirmedByResponse = catalogue.any { it.crConfirmedInResponse }

        if (catalogue.isEmpty()) {
            RestReportDiagnostics.stage("rest_empty")
            RestReportDiagnostics.pdfStats(0, 0, 0, 0)
            return@withContext RestFetchBundle(
                crNo = cleanCr,
                hosCode = cleanHos,
                catalogue = emptyList(),
                parsedReports = emptyList(),
                downloadedPdfs = emptyList(),
                diagnosticsSnapshot = RestReportDiagnostics.snapshot(),
                metadataOnlyCount = 0,
                pdfFetchedCount = 0,
                pdfAuthRequiredCount = 0,
                crConfirmedByResponse = false,
                warnings = listOf("NIMS reportList returned 0 report rows for this CR number.")
            )
        }

        RestReportDiagnostics.stage(
            if (crConfirmedByResponse) "rest_cr_confirmed_${catalogue.size}"
            else "rest_catalogue_${catalogue.size}_cr_not_echoed"
        )

        val semaphore = Semaphore(3)
        var completedPdfs = 0
        val pdfEligibleCount = catalogue.count { it.url.isNotBlank() }

        val itemOutcomes = coroutineScope {
            catalogue.mapIndexed { index, ref ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        ensureActive()
                        processCatalogueItem(ref, cleanCr, index, catalogue.size).also {
                            if (ref.url.isNotBlank()) {
                                completedPdfs += 1
                                onProgress("Processing report PDFs ($completedPdfs/$pdfEligibleCount)…", completedPdfs, maxOf(1, pdfEligibleCount))
                            }
                        }
                    }
                }
            }.awaitAll()
        }

        val parsedReports = itemOutcomes.map { it.parsedReport }
        val downloadedPdfs = itemOutcomes.mapNotNull { it.downloadedPdf }
        val pdfFetchedCount = downloadedPdfs.size
        val pdfAuthRequiredCount = itemOutcomes.count { it.authRequired }
        val metadataOnlyCount = catalogue.count { it.url.isBlank() && it.inlineText.isBlank() }

        RestReportDiagnostics.pdfStats(
            attempted = pdfEligibleCount,
            downloaded = pdfFetchedCount,
            authRequired = pdfAuthRequiredCount,
            parsed = parsedReports.count { it.labs.isNotEmpty() || it.cultures.isNotEmpty() }
        )

        val warnings = buildList {
            if (!crConfirmedByResponse) {
                add("REST JSON did not echo the patient CR field; PDFs and results should be verified against the requested CR.")
            }
            if (metadataOnlyCount > 0) {
                add("$metadataOnlyCount report(s) returned REST catalogue metadata only without a PDF token or URL.")
            }
            if (pdfAuthRequiredCount > 0) {
                add("$pdfAuthRequiredCount PDF link(s) required a NIMS session cookie. Tap the NIMS REST header badge to sign in and re-fetch.")
            }
        }

        RestFetchBundle(
            crNo = cleanCr,
            hosCode = cleanHos,
            catalogue = catalogue,
            parsedReports = parsedReports,
            downloadedPdfs = downloadedPdfs,
            diagnosticsSnapshot = RestReportDiagnostics.snapshot(),
            metadataOnlyCount = metadataOnlyCount,
            pdfFetchedCount = pdfFetchedCount,
            pdfAuthRequiredCount = pdfAuthRequiredCount,
            crConfirmedByResponse = crConfirmedByResponse,
            warnings = warnings
        )
    }

    private data class ItemOutcome(
        val parsedReport: ParsedReport,
        val downloadedPdf: DownloadedReportPdf? = null,
        val authRequired: Boolean = false
    )

    private suspend fun processCatalogueItem(
        ref: RestReportRef,
        expectedCr: String,
        index: Int,
        total: Int
    ): ItemOutcome {
        // 1. Try PDF or direct report URL fetch if available
        if (ref.url.isNotBlank()) {
            val fetchOutcome = runCatching { downloadReportUrl(ref.url) }
            fetchOutcome.onSuccess { fetched ->
                val classification = ReportResponseClassifier.classify(fetched.statusCode, fetched.contentType, fetched.bytes)
                if (classification == "html_login_or_session") {
                    return ItemOutcome(
                        parsedReport = metadataReport(
                            ref,
                            "PDF token returned NIMS login/session gate; tap NIMS REST badge to login optionally."
                        ),
                        authRequired = true
                    )
                }
                if (classification == "pdf_report") {
                    val extracted = pdfExtractor.extract(fetched.bytes)
                    if (extracted is PdfExtractionResult.Success) {
                        verifyTextCr(extracted.text, expectedCr)
                    }
                    val input = ReportInput(
                        reportId = ref.id,
                        reportName = ref.title,
                        dateSent = ref.date,
                        reportType = guessType(ref),
                        contentType = "application/pdf",
                        bytes = fetched.bytes,
                        safeSource = NimsUrlPolicy.safeSourceForHelper(ref.url)
                    )
                    val parsed = when (val result = onDeviceProcessor.parseReport(input)) {
                        is ProcessingResult.Success -> result.value.copy(
                            warnings = (result.value.warnings + result.warnings + metadataNotes(ref)).distinct()
                        )
                        is ProcessingResult.Unsupported -> metadataReport(ref, result.reason)
                        is ProcessingResult.Failure -> metadataReport(ref, result.userMessage)
                    }
                    val safeName = sanitizeFileName("${ref.title}_${ref.date.ifBlank { ref.id }}.pdf")
                    return ItemOutcome(
                        parsedReport = parsed,
                        downloadedPdf = DownloadedReportPdf(
                            reportId = ref.id,
                            reportName = ref.title,
                            dateSent = ref.date,
                            fileName = safeName,
                            bytes = fetched.bytes
                        )
                    )
                }
                if (classification == "html_report_content") {
                    val htmlText = fetched.bytes.toString(Charsets.UTF_8)
                    verifyTextCr(htmlText, expectedCr)
                    val input = ReportInput(
                        reportId = ref.id,
                        reportName = ref.title,
                        dateSent = ref.date,
                        reportType = guessType(ref),
                        contentType = "text/html",
                        bytes = fetched.bytes,
                        safeSource = NimsUrlPolicy.safeSourceForHelper(ref.url)
                    )
                    val parsed = when (val result = textProcessor.parseReport(input)) {
                        is ProcessingResult.Success -> result.value
                        is ProcessingResult.Unsupported -> metadataReport(ref, result.reason)
                        is ProcessingResult.Failure -> metadataReport(ref, result.userMessage)
                    }
                    return ItemOutcome(parsedReport = parsed)
                }
            }.onFailure { err ->
                if (err is CancellationException || err is IdentityMismatchException) throw err
                return ItemOutcome(metadataReport(ref, "PDF fetch ${index + 1}/$total failed: ${err.message ?: "network error"}"))
            }
        }

        // 2. Try inline clinical payload if REST JSON provided values or report text directly
        if (ref.inlineText.isNotBlank()) {
            verifyTextCr(ref.inlineText, expectedCr)
            val input = ReportInput(
                reportId = ref.id,
                reportName = ref.title,
                dateSent = ref.date,
                reportType = guessType(ref),
                contentType = "text/plain; charset=utf-8",
                bytes = ref.inlineText.toByteArray(Charsets.UTF_8)
            )
            val parsed = when (val res = textProcessor.parseReport(input)) {
                is ProcessingResult.Success -> res.value.copy(processorName = "REST Inline")
                is ProcessingResult.Unsupported -> metadataReport(ref, res.reason)
                is ProcessingResult.Failure -> metadataReport(ref, res.userMessage)
            }
            return ItemOutcome(parsedReport = parsed)
        }

        // 3. Metadata-only catalogue row
        return ItemOutcome(
            parsedReport = metadataReport(
                ref,
                buildList {
                    add("REST catalogue metadata only (no PDF token/URL returned).")
                    if (ref.sourceOrderId.isNotBlank()) add("Requisition ID: ${ref.sourceOrderId}")
                    if (ref.department.isNotBlank()) add("Dept: ${ref.department}")
                    if (ref.reportStage.isNotBlank()) add("Stage: ${ref.reportStage}")
                }.joinToString(" ")
            )
        )
    }

    private fun verifyTextCr(text: String, expectedCr: String) {
        val found = crInTextRegex.findAll(text).map { it.groupValues[1] }.toSet()
        if (found.any { it != expectedCr }) {
            throw IdentityMismatchException("Fetched report content contained a conflicting CR number.")
        }
    }

    private data class HttpBinaryResponse(
        val statusCode: Int,
        val contentType: String,
        val safePath: String,
        val bytes: ByteArray
    )

    private fun downloadReportUrl(url: String): HttpBinaryResponse {
        client.newCall(
            Request.Builder()
                .url(url)
                .header("Accept", "application/pdf,text/html,text/plain,*/*")
                .get()
                .build()
        ).execute().use { response ->
            val responseHost = response.request.url.host.lowercase()
            if (responseHost !in NimsUrls.HOSTS) throw IllegalStateException("Redirected off NIMS host.")
            val bytes = response.body?.bytes() ?: ByteArray(0)
            if (bytes.size > MAX_PDF_BYTES) throw IllegalStateException("Report exceeded 25 MB limit.")
            return HttpBinaryResponse(
                statusCode = response.code,
                contentType = response.header("Content-Type").orEmpty().substringBefore(';').ifBlank { "application/octet-stream" },
                safePath = SafeUrl.hostPath(response.request.url.toString()),
                bytes = bytes
            )
        }
    }

    private fun metadataReport(ref: RestReportRef, note: String): ParsedReport = ParsedReport(
        reportId = ref.id,
        reportName = ref.title,
        dateSent = ref.date,
        reportType = guessType(ref),
        warnings = listOf(note),
        processorName = "REST Catalogue"
    )

    private fun metadataNotes(ref: RestReportRef): List<String> = buildList {
        if (ref.department.isNotBlank()) add("Dept: ${ref.department}")
        if (ref.reportStage.isNotBlank()) add("Stage: ${ref.reportStage}")
    }

    private fun guessType(ref: RestReportRef): String {
        val t = "${ref.title} ${ref.department}".lowercase()
        return when {
            "culture" in t || "microbiology" in t || "sensitivity" in t -> "culture"
            "cbc" in t || "hemogram" in t || "haematology" in t || "hematology" in t -> "cbc"
            else -> "lab"
        }
    }

    private fun isAuthPage(code: Int, url: String, text: String): Boolean {
        if (code == 401 || code == 403) return true
        val sample = (url + " " + text.take(12_000)).lowercase()
        return "loginlogin.action" in sample ||
            "session expired" in sample ||
            "please login again" in sample ||
            ("captcha" in sample && ("password" in sample || "user id" in sample || "username" in sample))
    }

    private fun sanitizeFileName(name: String): String =
        name.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').take(80).ifBlank { "report.pdf" }

    companion object {
        private const val MAX_PDF_BYTES = 25 * 1024 * 1024
    }
}
