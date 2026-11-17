package org.kundakarlab.nimsfastsummarymobile.data.rest

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Read-only, PHI-free instrumentation for NIMS REST `reportList`.
 * Records field names, counts, HTTP timings, and CR confirmation status—never raw CRs, names, tokens, or lab values.
 */
object RestReportDiagnostics {
    data class ArrayCandidate(val path: String, val rows: JSONArray, val score: Int)

    private val metrics = linkedMapOf<String, String>()

    @Synchronized
    fun reset() {
        metrics.clear()
        metrics["rest.stage"] = "not_checked"
    }

    @Synchronized
    fun status(http: Int, bytes: Int, elapsedMs: Long, kind: String) {
        metrics["rest.httpStatus"] = http.toString()
        metrics["rest.responseBytes"] = bytes.toString()
        metrics["rest.elapsedMs"] = elapsedMs.toString()
        metrics["rest.responseType"] = when {
            kind.contains("json", true) -> "json"
            kind.contains("html", true) -> "html"
            kind.contains("text", true) -> "text"
            else -> "other"
        }
    }

    @Synchronized
    fun stage(value: String) {
        metrics["rest.stage"] = value.take(64)
    }

    @Synchronized
    fun pdfStats(attempted: Int, downloaded: Int, authRequired: Int, parsed: Int) {
        metrics["pdf.attempted"] = attempted.toString()
        metrics["pdf.downloaded"] = downloaded.toString()
        metrics["pdf.authRequired"] = authRequired.toString()
        metrics["pdf.parsed"] = parsed.toString()
    }

    @Synchronized
    fun elapsedMs(): Long = metrics["rest.elapsedMs"]?.toLongOrNull() ?: 0L

    @Synchronized
    fun snapshot(): String = buildString {
        metrics.entries.forEach { (k, v) -> appendLine("$k=$v") }
        append("rest.privacy=no_cr_names_tokens_urls_or_lab_values")
    }

    private fun canonical(s: String): String =
        s.lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")

    private val patientKeys = setOf("crno", "crnumber", "patientcrno", "patcrno")
    private val reportKeys = setOf(
        "reportname", "investigationname", "testname",
        "reportid", "reportno", "reportnumber", "labno", "labnumber", "labstudyno",
        "sampleno", "samplenumber", "reporturl", "reporttoken", "filename",
        "reportdate", "collectiondate", "reportingdate", "requisitionno", "reqdno",
        "specimenno", "accessionno", "url", "pdfurl", "downloadurl"
    )
    private val detailKeys = setOf(
        "parametername", "resultvalue", "result",
        "resulttext", "value", "observations", "results", "valuesbydate",
        "referrange", "referencerange", "unit", "units", "comments", "remark",
        "remarks", "organism", "isolate", "susceptibility", "antibiotics",
        "method", "reporttext", "reportcontent", "finding", "findings"
    )

    fun candidates(node: Any?): List<ArrayCandidate> {
        val items = mutableListOf<ArrayCandidate>()
        fun visit(value: Any?, path: String, depth: Int) {
            if (depth > 7 || items.size > 100) return
            when (value) {
                is JSONArray -> {
                    val size = value.length()
                    val objRows = (0 until minOf(24, size)).mapNotNull { value.optJSONObject(it) }
                    if (objRows.isNotEmpty()) {
                        val keys = objRows.flatMap { x -> x.keys().asSequence().toList() }
                            .map(::canonical).toSet()
                        val identity = keys.count { it in reportKeys }
                        val details = keys.count { it in detailKeys }
                        val score = identity * 5 + details * 2 +
                            if (keys.any { it in setOf("testname", "reportname", "investigationname") }) 8 else 0
                        items += ArrayCandidate(path, value, score)
                    }
                    for (i in 0 until minOf(size, 10)) visit(value.opt(i), "$path[]", depth + 1)
                }
                is JSONObject -> {
                    val names = value.keys().asSequence().toList()
                    for (key in names.take(100)) {
                        visit(value.opt(key), if (path == "$") "$.$key" else "$path.$key", depth + 1)
                    }
                }
            }
        }
        visit(node, "$", 0)
        return items
    }

    fun bestArray(payload: Any): JSONArray =
        candidates(payload).maxWithOrNull(compareBy<ArrayCandidate> { it.score }.thenBy { it.rows.length() })?.rows
            ?: JSONArray()

    fun inspect(payload: Any, expectedCr: String) {
        val arrays = candidates(payload)
        val selected = arrays.maxWithOrNull(compareBy<ArrayCandidate> { it.score }.thenBy { it.rows.length() })
        val objects = selected?.rows?.let { arr -> (0 until arr.length()).mapNotNull(arr::optJSONObject) }.orEmpty()
        val keys = objects.flatMap { obj -> obj.keys().asSequence().toList() }
        val names = keys.map(::canonical).toSet()
        val allowed = reportKeys + detailKeys + patientKeys + setOf(
            "data", "reports", "patient", "patientdetails", "status",
            "success", "message", "items", "list", "results", "result",
            "reportlist", "observation", "measurement", "measurements",
            "labname", "department", "lab", "reportstatus", "testcode",
            "referenceinterval", "referencevalue", "collectiondatetime",
            "reportingdatetime", "reportdetails", "reportdata", "datesent",
            "requisitiondate", "orderdate", "hoscode"
        )
        val fields = names.filter { it in allowed }.sorted().take(75)
        val present = listOf(
            "labno", "labnumber", "labstudyno", "sampleno", "samplenumber",
            "requisitionno", "reqdno", "reportnumber", "reportno",
            "collectiondate", "reportingdate", "reporturl", "filename", "reporttoken"
        ).filter { it in names }

        fun assign(key: String, value: Any) {
            synchronized(this) { metrics[key] = value.toString() }
        }
        assign("rest.rootType", if (payload is JSONArray) "array" else "object")
        assign("rest.arrayCount", arrays.size)
        assign("rest.candidateRows", selected?.rows?.length() ?: 0)
        assign("rest.fieldNames", fields.joinToString(","))
        assign("rest.identifierFieldsPresent", present.joinToString(","))
        assign("rest.rowsWithDocumentRef", objects.count { hasAny(it, "fileName", "reportUrl", "pdfUrl", "downloadUrl", "reportToken", "url", "token") })
        assign("rest.rowsWithOrderId", objects.count { hasAny(it, "REQDNO", "requisitionNo", "reqNo", "orderId") })

        val identityFields = listOf("crNo", "crNumber", "patientCrNo", "patCrNo")
        val root = payload as? JSONObject
        val patient = listOf("patient", "patientDetails", "patient_details", "data")
            .firstNotNullOfOrNull { root?.optJSONObject(it) }
        val rootCr = listOfNotNull(patient, root).firstNotNullOfOrNull { obj ->
            val normalized = obj.keys().asSequence().associateBy(::canonical)
            identityFields.firstNotNullOfOrNull { k ->
                normalized[canonical(k)]?.let { actual -> obj.optString(actual).takeIf(String::isNotBlank) }
            }
        }.orEmpty().filter(Char::isDigit)

        val rowCrs = objects.mapNotNull { obj ->
            val normalized = obj.keys().asSequence().associateBy(::canonical)
            identityFields.firstNotNullOfOrNull { k ->
                normalized[canonical(k)]?.let { actual -> obj.optString(actual).takeIf(String::isNotBlank) }
            }?.filter(Char::isDigit)
        }.filter(String::isNotBlank)

        val crEvidence = when {
            rootCr.isNotBlank() || rowCrs.isNotEmpty() ->
                if ((listOf(rootCr) + rowCrs).filter(String::isNotBlank).all { it == expectedCr }) "matching"
                else "conflict"
            else -> "not_returned"
        }
        assign("rest.crEvidence", crEvidence)
    }

    private fun hasAny(obj: JSONObject, vararg fields: String): Boolean {
        val names = obj.keys().asSequence().associateBy(::canonical)
        return fields.any { f ->
            val key = names[canonical(f)] ?: return@any false
            val v = obj.opt(key)
            v != null && v != JSONObject.NULL && v.toString().trim().let { s ->
                s.isNotBlank() && !s.equals("null", true)
            }
        }
    }
}
