package org.kundakarlab.nimsfastsummarymobile.data.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertSame
import org.json.JSONObject
import org.junit.Test
import org.kundakarlab.nimsfastsummarymobile.ui.models.Abnormality
import org.kundakarlab.nimsfastsummarymobile.ui.models.UiCultureRow
import org.kundakarlab.nimsfastsummarymobile.ui.models.UiLabTrendRow
import org.kundakarlab.nimsfastsummarymobile.ui.models.UiSourceReport
import org.kundakarlab.nimsfastsummarymobile.ui.models.UiSummary

class ChatGptExportBuilderTest {

    @Test
    fun optionalQuestionDoesNotReplaceOrMutateReviewedReport() {
        val original = ChatGptExportBundle("Clinical report", "Review this report", JSONObject())
        assertSame(original, ChatGptExportBuilder.withQuestion(original, "   "))
        val focused = ChatGptExportBuilder.withQuestion(original, "  Compare creatinine values  ")
        assertEquals("Question to prioritize: Compare creatinine values\n\nReview this report", focused.promptWithJson)
        assertEquals("Review this report", original.promptWithJson)
        assertSame(original.structuredJson, focused.structuredJson)
    }


    @Test
    fun buildsStructuredJsonWithAbnormalHighlightsCulturesAndPhysicianNote() {
        val summary = UiSummary(
            sourceReports = listOf(
                UiSourceReport(
                    dateSent = "14-Nov-2026",
                    reportName = "Complete Blood Picture",
                    type = "lab",
                    status = "parsed",
                    notes = "",
                    hasError = false
                ),
                UiSourceReport(
                    dateSent = "11-Nov-2026",
                    reportName = "MRI Brain",
                    type = "other",
                    status = "metadata",
                    notes = "Report metadata only (no PDF link)",
                    hasError = false
                )
            ),
            labTrends = listOf(
                UiLabTrendRow(
                    parameter = "Creatinine",
                    latestValue = "2.1 mg/dL",
                    latestDate = "14-Nov-2026",
                    previousValue = "1.4 mg/dL",
                    previousDate = "11-Nov-2026",
                    trendText = "rising",
                    abnormality = Abnormality.HIGH,
                    history = listOf("14-Nov-2026" to "2.1 mg/dL", "11-Nov-2026" to "1.4 mg/dL")
                ),
                UiLabTrendRow(
                    parameter = "Sodium",
                    latestValue = "139 mEq/L",
                    latestDate = "14-Nov-2026",
                    previousValue = null,
                    previousDate = null,
                    trendText = "stable",
                    abnormality = Abnormality.NORMAL,
                    history = listOf("14-Nov-2026" to "139 mEq/L")
                )
            ),
            cultures = listOf(
                UiCultureRow(
                    collectionDate = "12-Nov-2026",
                    cultureNo = "C-101",
                    specimen = "Blood",
                    site = "Peripheral Line",
                    organism = "Klebsiella pneumoniae",
                    growth = "growth_detected",
                    status = "growth_detected",
                    sensitivitySummary = "Meropenem: Susceptible; Ceftriaxone: Resistant",
                    comment = "Stage: Final Report"
                )
            ),
            interpretation = listOf("Creatinine rising from 1.4 to 2.1 mg/dL"),
            editableNote = "Post-op Day 3 fever"
        )

        val bundle = ChatGptExportBuilder.build(
            crNo = "331012600686532",
            hosCode = "33101",
            summary = summary,
            crConfirmedByResponse = true,
            pdfFetchedCount = 2,
            metadataOnlyCount = 1
        )

        assertEquals("nims_rest_clinical_export_v1", bundle.structuredJson.getString("schema"))
        assertEquals("331012600686532", bundle.structuredJson.getString("patient_cr"))
        assertEquals(1, bundle.structuredJson.getJSONArray("abnormal_highlights").length())
        assertEquals("Creatinine", bundle.structuredJson.getJSONArray("abnormal_highlights").getJSONObject(0).getString("parameter"))
        assertEquals("Post-op Day 3 fever", bundle.structuredJson.getString("physician_note"))
        assertTrue(bundle.promptWithJson.contains("CR 331012600686532"))
        assertTrue(bundle.promptWithJson.contains("Post-op Day 3 fever"))
        assertTrue(bundle.promptWithJson.contains("never invent or extrapolate missing values"))
    }
}
