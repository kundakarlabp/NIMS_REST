package org.kundakarlab.nimsfastsummarymobile.data.rest

import org.json.JSONArray
import org.json.JSONObject
import org.kundakarlab.nimsfastsummarymobile.NimsReportTemplate
import org.kundakarlab.nimsfastsummarymobile.ReportTemplate
import java.net.URI
import java.net.URLEncoder

object NimsRestPayloadParser {
    private val crKeys = listOf("crNo", "cr_no", "crNumber", "cr_number", "patientCrNo", "patient_cr_no", "patCrNo", "pat_cr_no")
    private val titleKeys = listOf("reportName", "report_name", "investigationName", "investigation_name", "testName", "test_name", "investigation", "test", "name")
    private val dateKeys = listOf("dateSent", "date_sent", "sampleDate", "sample_date", "collectionDate", "requisitionDate", "requisition_date", "reportingDate", "reportedDate", "reportDate", "report_date", "date")
    private val sentKeys = listOf("dateSent", "date_sent", "sampleSentDate", "sample_sent_date", "sentDate")
    private val orderKeys = listOf("requisitionDate", "requisition_date", "orderDate", "order_date", "orderedDate", "ordered_date")
    private val reportedKeys = listOf("reportingDate", "reporting_date", "reportedDate", "reported_date", "reportDate", "report_date", "validationDate", "validation_date")
    private val collectionKeys = listOf("collectionDate", "collectionDateTime", "sampleCollectionDate", "collection_date")
    private val reportNumberKeys = listOf("reportNo", "reportNumber", "report_no", "report_number")
    private val stageKeys = listOf("reportStage", "report_stage", "stage", "reportStatus")
    private val orderIdKeys = listOf("orderId", "order_id", "sourceOrderId", "requisitionNo", "reqNo", "REQDNO")
    private val sampleKeys = listOf("sampleNo", "sample_no", "sampleNumber", "sample_number", "specimenNo", "specimen_no")
    private val labKeys = listOf("labStudyNo", "labStudyNumber", "labNo", "lab_no", "labNumber", "lab_number", "accessionNo", "accession_no")
    private val departmentKeys = listOf("department", "dept", "lab", "labName", "laboratory", "section")
    private val urlKeys = listOf("url", "reportUrl", "report_url", "pdfUrl", "pdf_url", "href", "downloadUrl", "download_url")
    private val tokenKeys = listOf("fileName", "filename", "file_name", "reportToken", "report_token", "token", "reportFileName", "report_file_name", "pdfFileName", "pdf_file_name", "reportRef", "documentRef")
    private val idKeys = listOf("reportId", "report_id", "requisitionNo", "requisition_no", "reqNo", "req_no", "REQDNO", "labNo", "lab_no", "accessionNo", "accession_no", "id")
    private val inlineTextKeys = listOf("reportText", "report_text", "reportContent", "report_content", "findings", "finding", "resultText", "result_text")

    private val template = ReportTemplate(
        origin = NimsUrls.WWW_ORIGIN,
        pathname = NimsUrls.REPORT_PATH
    )

    fun parseRest(payload: Any, expectedCr: String): List<RestReportRef> {
        val rows = RestReportDiagnostics.bestArray(payload)
        val objects = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }

        val root = payload as? JSONObject
        val patient = listOf("patient", "patientDetails", "patient_details", "data")
            .firstNotNullOfOrNull { key -> root?.optJSONObject(key) } ?: root

        val returnedCr = first(patient, crKeys).filter(Char::isDigit)
            .ifBlank { first(objects.firstOrNull(), crKeys).filter(Char::isDigit) }
        val rowCrs = objects.map { first(it, crKeys).filter(Char::isDigit) }.filter { it.isNotBlank() }

        if (returnedCr.isNotBlank() && returnedCr != expectedCr) {
            throw IdentityMismatchException("NIMS REST returned a different patient CR ($returnedCr vs requested $expectedCr).")
        }
        if (rowCrs.any { it != expectedCr }) {
            throw IdentityMismatchException("NIMS REST returned conflicting patient CR rows.")
        }

        val crConfirmed = returnedCr == expectedCr || rowCrs.any { it == expectedCr }

        return objects.mapIndexedNotNull { index, row ->
            val title = first(row, titleKeys).ifBlank { "Investigation report" }
            val sentDate = first(row, sentKeys)
            val reportedDate = first(row, reportedKeys)
            val collectionDateTime = first(row, collectionKeys)
            val orderedDate = first(row, orderKeys)
            val date = first(row, dateKeys).ifBlank { reportedDate }.ifBlank { collectionDateTime }
            val labNumber = first(row, labKeys)
            val sampleNumber = first(row, sampleKeys)
            val department = first(row, departmentKeys)

            val rawUrl = first(row, urlKeys)
            val rawToken = first(row, tokenKeys)
            val directSafeUrl = safeReportUrl(rawUrl)
            val resolvedToken = when {
                NimsReportTemplate.isSafeTransientReportArg(rawToken) -> rawToken.trim()
                directSafeUrl.isBlank() && NimsReportTemplate.isSafeTransientReportArg(rawUrl) -> rawUrl.trim()
                else -> extractTokenFromUrl(rawUrl)
            }
            val resolvedUrl = directSafeUrl.ifBlank {
                if (resolvedToken.isNotBlank()) NimsReportTemplate.directReportUrlOrNull(template, resolvedToken).orEmpty()
                else ""
            }
            val inlineText = buildInlineClinicalText(row)
            val id = first(row, idKeys).ifBlank { resolvedToken }.ifBlank {
                Integer.toHexString("$title|$date|$index".hashCode())
            }

            if (title.isBlank() && resolvedUrl.isBlank() && inlineText.isBlank()) {
                null
            } else {
                RestReportRef(
                    id = id,
                    title = title,
                    date = date,
                    department = department,
                    url = resolvedUrl,
                    token = resolvedToken,
                    sentDate = sentDate,
                    reportedDate = reportedDate,
                    collectionDateTime = collectionDateTime,
                    orderDate = orderedDate,
                    labNumber = labNumber,
                    sampleNumber = sampleNumber,
                    reportNumber = first(row, reportNumberKeys),
                    reportStage = first(row, stageKeys),
                    sourceOrderId = first(row, orderIdKeys),
                    documentReference = resolvedToken.ifBlank { resolvedUrl },
                    inlineText = inlineText,
                    crConfirmedInResponse = crConfirmed,
                    sourceTag = if (crConfirmed) "nims_rest_reportList" else "nims_rest_reportList_context"
                )
            }
        }
    }

    private fun buildInlineClinicalText(row: JSONObject): String {
        val rawInline = first(row, inlineTextKeys)
        val paramName = first(row, listOf("parameterName", "parameter_name", "paramName", "parameter"))
        val resultVal = first(row, listOf("resultValue", "result_value", "result", "value"))
        val unit = first(row, listOf("unit", "units"))
        val refRange = first(row, listOf("referRange", "referenceRange", "referenceInterval"))
        val parts = mutableListOf<String>()
        if (rawInline.isNotBlank()) parts += rawInline
        if (paramName.isNotBlank() && resultVal.isNotBlank()) {
            val rangeSuffix = if (refRange.isNotBlank()) " ($refRange)" else ""
            parts += "$paramName: $resultVal $unit$rangeSuffix".trim()
        }
        val nestedObs = row.optJSONArray("observations") ?: row.optJSONArray("results") ?: row.optJSONArray("measurements")
        if (nestedObs != null) {
            for (i in 0 until nestedObs.length()) {
                val obs = nestedObs.optJSONObject(i) ?: continue
                val p = first(obs, listOf("parameterName", "parameter_name", "name", "parameter", "testName"))
                val v = first(obs, listOf("resultValue", "result_value", "result", "value"))
                val u = first(obs, listOf("unit", "units"))
                if (p.isNotBlank() && v.isNotBlank()) parts += "$p: $v $u".trim()
            }
        }
        return parts.joinToString("\n").trim()
    }

    fun reportUrlForToken(raw: String): String {
        val trimmed = raw.trim()
        if (!NimsReportTemplate.isSafeTransientReportArg(trimmed)) return ""
        return NimsReportTemplate.directReportUrlOrNull(template, trimmed)
            ?: (NimsUrls.WWW_ORIGIN + NimsUrls.REPORT_PATH +
                "?hmode=PRINTREPORT&fileName=" + URLEncoder.encode(trimmed, Charsets.UTF_8.name()).replace("+", "%20"))
    }

    fun safeReportUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        val candidate = if (trimmed.startsWith("/")) NimsUrls.WWW_ORIGIN + trimmed else trimmed
        return runCatching {
            val uri = URI(candidate)
            val host = uri.host?.lowercase().orEmpty()
            if (!uri.scheme.equals("https", true) || host !in NimsUrls.HOSTS) return ""
            if (uri.rawUserInfo != null || uri.port !in listOf(-1, 443)) return ""
            if (uri.path != NimsUrls.REPORT_PATH) return ""
            if (!Regex("""(?:^|&)hmode=PRINTREPORT(?:&|$)""", RegexOption.IGNORE_CASE).containsMatchIn(uri.rawQuery.orEmpty())) {
                return ""
            }
            candidate
        }.getOrDefault("")
    }

    private fun extractTokenFromUrl(rawUrl: String): String {
        if (rawUrl.isBlank()) return ""
        val match = Regex("""(?:[?&]fileName=)([^&#\s]+)""", RegexOption.IGNORE_CASE).find(rawUrl)
            ?: return ""
        return match.groupValues[1].trim().takeIf { NimsReportTemplate.isSafeTransientReportArg(it) }.orEmpty()
    }

    private fun first(row: JSONObject?, keys: List<String>): String {
        if (row == null) return ""
        val actual = row.keys().asSequence().associateBy { it.lowercase() }
        keys.forEach { preferred ->
            val key = actual[preferred.lowercase()] ?: preferred
            val value = row.opt(key)
            if (value != null && value != JSONObject.NULL) {
                val text = value.toString().trim()
                if (text.isNotBlank() && !text.equals("null", true)) return text
            }
        }
        return ""
    }
}
