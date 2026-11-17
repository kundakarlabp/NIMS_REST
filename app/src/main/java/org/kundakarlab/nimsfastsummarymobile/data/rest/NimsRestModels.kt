package org.kundakarlab.nimsfastsummarymobile.data.rest

import org.kundakarlab.nimsfastsummarymobile.domain.model.ParsedReport

object NimsUrls {
    const val WWW_ORIGIN = "https://www.nimsts.edu.in"
    const val APEX_ORIGIN = "https://nimsts.edu.in"
    const val LOGIN_URL = "$WWW_ORIGIN/AHIMSG5/hissso/loginLogin.action"
    const val CR_REPORTS_URL = "$WWW_ORIGIN/HISInvestigationG5/new_investigation/viewcrnowisereportprocess.cnt"
    const val REPORT_PATH = "/HISInvestigationG5/new_investigation/invDuplicateResultReportPrinting.cnt"
    const val REPORT_LIST_API = "$APEX_ORIGIN/HBIMS/services/restful/invService/reportList"
    const val DEFAULT_HOSPITAL_CODE = "33101"
    val HOSTS = setOf("nimsts.edu.in", "www.nimsts.edu.in")
    const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
}

data class RestReportRef(
    val id: String,
    val title: String,
    val date: String,
    val department: String,
    val url: String,
    val token: String = "",
    val sentDate: String = "",
    val reportedDate: String = "",
    val collectionDateTime: String = "",
    val orderDate: String = "",
    val labNumber: String = "",
    val sampleNumber: String = "",
    val reportNumber: String = "",
    val reportStage: String = "",
    val sourceOrderId: String = "",
    val documentReference: String = "",
    val inlineText: String = "",
    val crConfirmedInResponse: Boolean = false,
    val sourceTag: String = "nims_rest_reportList"
)

data class DownloadedReportPdf(
    val reportId: String,
    val reportName: String,
    val dateSent: String,
    val fileName: String,
    val bytes: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DownloadedReportPdf) return false
        return reportId == other.reportId && fileName == other.fileName && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * reportId.hashCode() + fileName.hashCode()
}

data class RestFetchBundle(
    val crNo: String,
    val hosCode: String,
    val catalogue: List<RestReportRef>,
    val parsedReports: List<ParsedReport>,
    val downloadedPdfs: List<DownloadedReportPdf>,
    val diagnosticsSnapshot: String,
    val metadataOnlyCount: Int,
    val pdfFetchedCount: Int,
    val pdfAuthRequiredCount: Int,
    val crConfirmedByResponse: Boolean,
    val warnings: List<String>
)

class AuthenticationRequiredException(message: String = "NIMS login session required for this endpoint or PDF.") :
    IllegalStateException(message)

class IdentityMismatchException(message: String) : IllegalStateException(message)
