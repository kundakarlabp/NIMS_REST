package org.kundakarlab.nimsfastsummarymobile.data.rest

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NimsRestPayloadParserTest {

    @Test
    fun parsesNestedReportListAndBuildsPrintReportUrlFromFileNameToken() {
        val expectedCr = "331012600686532"
        val payload = JSONObject(
            """
            {
              "status": "1",
              "patientDetails": {
                "crNo": "331012600686532"
              },
              "reportList": [
                {
                  "testName": "Complete Blood Picture",
                  "department": "Pathology",
                  "sampleDate": "12-Nov-2026",
                  "labNo": "LAB-101",
                  "requisitionNo": "REQ-99",
                  "fileName": "331012600686532_33101_0_12345.pdf"
                },
                {
                  "testName": "Serum Electrolytes",
                  "department": "Biochemistry",
                  "sampleDate": "13-Nov-2026"
                }
              ]
            }
            """.trimIndent()
        )

        val rows = NimsRestPayloadParser.parseRest(payload, expectedCr)

        assertEquals(2, rows.size)
        val first = rows[0]
        assertEquals("Complete Blood Picture", first.title)
        assertEquals("Pathology", first.department)
        assertEquals("331012600686532_33101_0_12345.pdf", first.token)
        assertTrue(first.url.contains(NimsUrls.REPORT_PATH))
        assertTrue(first.url.contains("hmode=PRINTREPORT"))
        assertTrue(first.url.contains("fileName=331012600686532_33101_0_12345.pdf"))
        assertTrue(first.crConfirmedInResponse)

        val second = rows[1]
        assertEquals("Serum Electrolytes", second.title)
        assertEquals("", second.token)
        assertEquals("", second.url)
    }

    @Test(expected = IdentityMismatchException::class)
    fun failsClosedWhenRootPatientCrDoesNotMatchRequestedCr() {
        val payload = JSONObject(
            """
            {
              "patient": { "crNo": "999999999999999" },
              "reportList": [
                { "testName": "Creatinine", "fileName": "abc.pdf" }
              ]
            }
            """.trimIndent()
        )

        NimsRestPayloadParser.parseRest(payload, "331012600686532")
    }

    @Test(expected = IdentityMismatchException::class)
    fun failsClosedWhenRowContainsConflictingCr() {
        val payload = JSONArray(
            """
            [
              { "crNo": "331012600686532", "testName": "Hb", "fileName": "a.pdf" },
              { "crNo": "111111111111111", "testName": "Urea", "fileName": "b.pdf" }
            ]
            """.trimIndent()
        )

        NimsRestPayloadParser.parseRest(payload, "331012600686532")
    }

    @Test
    fun extractsInlineClinicalValuesAndMarksUnconfirmedCrWhenAbsentFromResponse() {
        val payload = JSONObject(
            """
            {
              "data": {
                "reports": [
                  {
                    "investigationName": "Renal Function",
                    "reportingDate": "14-Nov-2026",
                    "parameterName": "Creatinine",
                    "resultValue": "1.9",
                    "unit": "mg/dL",
                    "observations": [
                      { "parameterName": "Blood Urea", "resultValue": "54", "unit": "mg/dL" }
                    ]
                  }
                ]
              }
            }
            """.trimIndent()
        )

        val rows = NimsRestPayloadParser.parseRest(payload, "331012600686532")
        assertEquals(1, rows.size)
        assertFalse(rows[0].crConfirmedInResponse)
        assertTrue(rows[0].inlineText.contains("Creatinine: 1.9 mg/dL"))
        assertTrue(rows[0].inlineText.contains("Blood Urea: 54 mg/dL"))
    }

    @Test
    fun rejectsUnsafeOrExternalReportUrls() {
        assertEquals("", NimsRestPayloadParser.safeReportUrl("https://evil.example.com${NimsUrls.REPORT_PATH}?hmode=PRINTREPORT&fileName=x.pdf"))
        assertEquals("", NimsRestPayloadParser.safeReportUrl("http://nimsts.edu.in${NimsUrls.REPORT_PATH}?hmode=PRINTREPORT&fileName=x.pdf"))
        val ok = NimsRestPayloadParser.safeReportUrl("${NimsUrls.REPORT_PATH}?hmode=PRINTREPORT&fileName=test_1.pdf")
        assertEquals("https://www.nimsts.edu.in${NimsUrls.REPORT_PATH}?hmode=PRINTREPORT&fileName=test_1.pdf", ok)
    }

    @Test
    fun diagnosticsSnapshotNeverContainsPhi() {
        RestReportDiagnostics.reset()
        val payload = JSONObject(
            """
            {
              "patient": { "crNo": "331012600686532", "patientName": "Confidential Patient" },
              "reportList": [
                { "testName": "Secret Lab", "fileName": "SECRET_TOKEN_987", "resultValue": "19.5" }
              ]
            }
            """.trimIndent()
        )
        RestReportDiagnostics.inspect(payload, "331012600686532")
        val snap = RestReportDiagnostics.snapshot()
        assertFalse(snap.contains("331012600686532"))
        assertFalse(snap.contains("Confidential Patient"))
        assertFalse(snap.contains("SECRET_TOKEN_987"))
        assertFalse(snap.contains("19.5"))
        assertTrue(snap.contains("rest.crEvidence=matching"))
    }
}
