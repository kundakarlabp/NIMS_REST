package org.kundakarlab.nimsfastsummarymobile.data.export

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject
import org.kundakarlab.nimsfastsummarymobile.ui.models.Abnormality
import org.kundakarlab.nimsfastsummarymobile.ui.models.UiSummary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ChatGptExportBundle(
    val shareSubject: String,
    val promptWithJson: String,
    val structuredJson: JSONObject
)

object ChatGptExportBuilder {
    private const val CHATGPT_PACKAGE = "com.openai.chatgpt"

    fun build(
        crNo: String,
        hosCode: String,
        summary: UiSummary,
        crConfirmedByResponse: Boolean,
        pdfFetchedCount: Int,
        metadataOnlyCount: Int
    ): ChatGptExportBundle {
        val exportedAt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date())
        val abnormalLabs = summary.labTrends.filter {
            it.abnormality == Abnormality.CRITICAL || it.abnormality == Abnormality.HIGH || it.abnormality == Abnormality.LOW
        }
        val metadataReports = summary.sourceReports.filter {
            it.notes.contains("metadata only", true) || it.hasError
        }

        val payload = JSONObject()
            .put("schema", "nims_rest_clinical_export_v1")
            .put("patient_cr", crNo)
            .put("hospital_code", hosCode)
            .put("exported_at", exportedAt)
            .put("cr_confirmed_in_rest_json", crConfirmedByResponse)
            .put("date_range", summary.dateRange)
            .put(
                "report_counts",
                JSONObject()
                    .put("total", summary.sourceReports.size)
                    .put("parsed", summary.parsedReportCount)
                    .put("pdfs_downloaded", pdfFetchedCount)
                    .put("metadata_only_or_pending", metadataOnlyCount)
            )
            .put(
                "abnormal_highlights",
                JSONArray().apply {
                    abnormalLabs.forEach { row ->
                        put(
                            JSONObject()
                                .put("parameter", row.parameter)
                                .put("latest_value", row.latestValue)
                                .put("latest_date", row.latestDate)
                                .put("abnormality", row.abnormality.name.lowercase())
                                .put("trend", row.trendText)
                                .put("previous_value", row.previousValue.orEmpty())
                        )
                    }
                }
            )
            .put(
                "lab_trends",
                JSONArray().apply {
                    summary.labTrends.forEach { row ->
                        put(
                            JSONObject()
                                .put("parameter", row.parameter)
                                .put("latest", "${row.latestValue} (${row.latestDate})".trim())
                                .put("previous", row.previousValue?.let { "$it (${row.previousDate.orEmpty()})".trim() }.orEmpty())
                                .put("trend", row.trendText)
                                .put("flag", row.abnormality.name.lowercase())
                                .put("history", JSONArray(row.history.take(8).map { "${it.first}: ${it.second}" }))
                        )
                    }
                }
            )
            .put(
                "cultures",
                JSONArray().apply {
                    summary.cultures.forEach { c ->
                        put(
                            JSONObject()
                                .put("collection_date", c.collectionDate)
                                .put("specimen", c.site.ifBlank { c.specimen })
                                .put("status", c.status)
                                .put("organism", c.organism)
                                .put("sensitivity", c.sensitivitySummary)
                                .put("notes", c.comment)
                        )
                    }
                }
            )
            .put(
                "source_catalogue",
                JSONArray().apply {
                    summary.sourceReports.forEach { r ->
                        put(
                            JSONObject()
                                .put("date", r.dateSent)
                                .put("report", r.reportName)
                                .put("status", r.status)
                                .put("notes", r.notes)
                        )
                    }
                }
            )
            .put("local_interpretation", JSONArray(summary.interpretation.take(12)))
            .put("physician_note", summary.editableNote.trim())

        val prompt = buildString {
            appendLine("Please act as a clinical decision-support assistant reviewing NIMS laboratory data fetched via NIMS REST for CR $crNo (Hospital $hosCode).")
            appendLine("Analyze the structured JSON below and organize your response into:")
            appendLine("1. Immediate Critical & Abnormal Lab Highlights (with trajectory from prior values).")
            appendLine("2. Organ-System Trend Summary (Hematology, Renal/Electrolytes, Liver, Coagulation, Inflammatory).")
            appendLine("3. Microbiology & Culture Antibiogram Summary (organisms, interim/final stage, resistance markers, susceptible agents).")
            if (metadataReports.isNotEmpty()) {
                appendLine("4. Pending / Metadata-Only Reports: explicitly list reports without numeric/PDF values (${metadataReports.size} item(s))—never invent or extrapolate missing values.")
            }
            if (summary.editableNote.isNotBlank()) {
                appendLine("Consider this physician context: ${summary.editableNote.trim()}")
            }
            appendLine()
            appendLine("--- NIMS REST STRUCTURED JSON ---")
            appendLine(payload.toString(2))
        }

        return ChatGptExportBundle(
            shareSubject = "NIMS REST Clinical JSON — CR $crNo",
            promptWithJson = prompt,
            structuredJson = payload
        )
    }

    fun shareToChatGpt(context: Context, bundle: ChatGptExportBundle): String {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(bundle.shareSubject, bundle.promptWithJson))

        val baseIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, bundle.shareSubject)
            putExtra(Intent.EXTRA_TEXT, bundle.promptWithJson)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val directChatGpt = Intent(baseIntent).apply { `package` = CHATGPT_PACKAGE }
        val resolvedChatGpt = context.packageManager.resolveActivity(directChatGpt, 0)
        return if (resolvedChatGpt != null) {
            runCatching {
                context.startActivity(directChatGpt)
                "Copied prompt + JSON and opened ChatGPT."
            }.getOrElse {
                context.startActivity(Intent.createChooser(baseIntent, "Share NIMS REST JSON to ChatGPT").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "Copied prompt + JSON; select ChatGPT in share sheet."
            }
        } else {
            context.startActivity(Intent.createChooser(baseIntent, "Share NIMS REST JSON to ChatGPT").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "Copied prompt + JSON; choose ChatGPT or another app."
        }
    }
}
