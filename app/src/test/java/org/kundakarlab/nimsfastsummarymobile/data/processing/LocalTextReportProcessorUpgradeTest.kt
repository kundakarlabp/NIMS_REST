package org.kundakarlab.nimsfastsummarymobile.data.processing

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kundakarlab.nimsfastsummarymobile.domain.model.NumericComparator
import org.kundakarlab.nimsfastsummarymobile.domain.model.ReportInput
import org.kundakarlab.nimsfastsummarymobile.domain.processing.ProcessingResult

class LocalTextReportProcessorUpgradeTest {

    private val processor = LocalTextReportProcessor()

    @Test
    fun decodesLiteralHtmlEntitiesRejectsHisSentinelValuesAndExtractsExpandedChemistry() = runBlocking {
        val raw = """
            Collection Date: 14-Nov-2026
            Serum Creatinine: -1
            Hemoglobin: Combo1
            CRP: lt;0.5 mg/dL
            Troponin I: 0.18 ng/mL (0.00 - 0.04)
            TSH: 6.8 µIU/mL (0.4 - 4.5)
            Serum Lactate: 3.1 mmol/L
        """.trimIndent()

        val result = processor.parseReport(
            ReportInput(
                reportId = "r1",
                reportName = "Chemistry Panel",
                dateSent = "14-Nov-2026",
                reportType = "lab",
                bytes = raw.toByteArray(Charsets.UTF_8),
                contentType = "text/plain"
            )
        )

        assertTrue(result is ProcessingResult.Success)
        val parsed = (result as ProcessingResult.Success).value
        assertFalse(parsed.labs.any { it.canonicalCode == "CREAT" })
        assertFalse(parsed.labs.any { it.canonicalCode == "HB" })

        val crp = parsed.labs.first { it.canonicalCode == "CRP" }
        assertEquals(NumericComparator.LESS_THAN, crp.comparator)
        assertEquals(0.5, crp.numericValue ?: 0.0, 0.001)

        assertTrue(parsed.labs.any { it.canonicalCode == "TROP" })
        assertTrue(parsed.labs.any { it.canonicalCode == "TSH" })
        assertTrue(parsed.labs.any { it.canonicalCode == "LACT" })
    }

    @Test
    fun extractsCultureStageAndBottleMetadata() {
        val text = """
            Specimen: Blood Culture
            Interim 48 hrs Preliminary Report
            Fan Bottle No: B-4421
            Organism: Escherichia coli
            SENSITIVITY REPORT
            Meropenem Sensitive
            Ceftriaxone Resistant
        """.trimIndent()

        val cultures = CultureTextParser.parse(text, "14-Nov-2026")
        assertEquals(1, cultures.size)
        val c = cultures.first()
        assertEquals("Escherichia coli", c.organism)
        assertTrue(c.comments.any { it.startsWith("Stage:") && it.contains("48 hrs", true) })
        assertTrue(c.comments.any { it.startsWith("Bottle/Set:") && it.contains("B-4421", true) })
        assertEquals(2, c.susceptibility.size)
    }
}
