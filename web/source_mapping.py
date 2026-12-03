"""Pure mapping of approved NIMS source captures; no networking or credentials.

Reference: NIMS-Chrome extension/src/bulkNormalizer.js and the source
integration audit (5 November 2026). Keep Custom Sheet values and the REST
catalogue separate. A source date is not necessarily a collection/report date.
"""
from datetime import datetime
import re

CR = re.compile(r"^[0-9]{15}$")
CR_KEYS = ("crno", "cr_no", "crnumber", "cr_number", "patientcrno", "patcrno", "patient_cr_no", "pat_cr_no")


def field(record, *keys):
    lower = {str(k).lower(): v for k, v in record.items()}
    for key in keys:
        value = lower.get(key.lower())
        if value is not None and isinstance(value, (str, int, float)) and not isinstance(value, bool):
            text = str(value).strip()
            if text and text.lower() not in ("none", "null"):
                return text
    return ""


def assert_cr(cr):
    if not isinstance(cr, str) or not CR.fullmatch(cr):
        raise ValueError("Invalid CR")


def identity(record, requested_cr, *, required):
    returned = {str(v).strip() for k, v in record.items()
                if str(k).lower() in CR_KEYS and v is not None and str(v).strip()}
    if returned and returned != {requested_cr}:
        raise ValueError("Source CR mismatch")
    if required and not returned:
        raise ValueError("Source CR not independently confirmed")
    return bool(returned)


def source_date(raw):
    """Normalize only an explicit date; retain unfamiliar formats unchanged."""
    raw = str(raw).strip()
    try:
        return datetime.strptime(raw, "%d-%b-%Y").date().isoformat()
    except ValueError:
        return raw


def normalize_custom_sheet(payload, cr):
    """Map the documented groups/rows/valuesByDate capture, preserving cell order.

    This accepts an explicit CR-confirmed capture, not an arbitrary raw HTTP
    response or an unverified browser session. Completeness is not established.
    """
    assert_cr(cr)
    if not isinstance(payload, dict):
        raise ValueError("Expected Custom Sheet object")
    identity(payload, cr, required=True)
    if "status" in payload and str(payload["status"]) != "1":
        raise ValueError("Custom Sheet source reported failure")
    groups = payload.get("groups")
    if not isinstance(groups, list):
        raise ValueError("Expected Custom Sheet groups")
    observations = []
    warnings = []
    for gi, group in enumerate(groups):
        if not isinstance(group, dict) or not isinstance(group.get("rows"), list):
            raise ValueError("Invalid Custom Sheet group")
        identity(group, cr, required=False)
        test = field(group, "testName")
        if not test:
            raise ValueError("Missing test name")
        for ri, row in enumerate(group["rows"]):
            if not isinstance(row, dict) or not isinstance(row.get("valuesByDate"), dict):
                raise ValueError("Invalid Custom Sheet row")
            identity(row, cr, required=False)
            parameter = field(row, "parameterName")
            if not parameter:
                raise ValueError("Missing parameter name")
            for date, raw in row["valuesByDate"].items():
                if raw is None or (isinstance(raw, str) and not raw.strip()):
                    continue
                if not isinstance(raw, (str, int, float)) or isinstance(raw, bool):
                    raise ValueError("Unsupported clinical cell type")
                flag = ""
                for key in ("flagsByDate", "abnormalByDate", "flagByDate"):
                    flags = row.get(key)
                    if isinstance(flags, dict) and date in flags:
                        flag = field(flags, date)
                        if flag:
                            break
                flag = flag or field(row, "abnormal", "flag")
                observations.append({
                    "source": "GETMETABOLICDATA",
                    "group_index": gi, "row_index": ri,
                    "test": test, "parameter": parameter,
                    "source_date_raw": str(date),
                    "source_date": source_date(date),
                    "date_semantics": "custom_sheet_source_date",
                    "value": str(raw), "unit": field(row, "unit"),
                    "reference_range": field(row, "refRange", "referenceRange"),
                    "source_flag": flag,
                    "source_event_match": "not_independently_verified",
                })
    if not observations:
        warnings.append("No populated Custom Sheet cells")
    return {"source": "GETMETABOLICDATA", "cr_confirmed": True,
            "complete": False, "observations": observations, "warnings": warnings}


def normalize_report_catalogue(rows, cr):
    """Map an observed reportList array as metadata only; never derive PDF URLs."""
    assert_cr(cr)
    if not isinstance(rows, list):
        raise ValueError("Expected reportList array")
    inventory = []
    for index, row in enumerate(rows):
        if not isinstance(row, dict):
            raise ValueError("Invalid catalogue row")
        confirmed = identity(row, cr, required=False)
        title = field(row, "testname", "test_name", "reportname", "report_name", "investigationname", "investigation_name")
        if not title:
            raise ValueError("Missing catalogue test name")
        inventory.append({
            "source": "reportList", "row_index": index, "title": title,
            "requisition_number": field(row, "reqdno", "requisitionNo", "requisition_no", "reqNo"),
            "reported_date_raw": field(row, "reportdate", "reportedDate"),
            "collection_date_raw": field(row, "collectionDate", "collectedDate"),
            "lab_number": field(row, "labNo", "lab_no", "labNumber", "lab_number", "labId", "lab_id", "accessionNo", "accession_no"),
            "specimen": field(row, "specimen", "sampleType"),
            "source_cr_confirmed": confirmed,
            "pdf_reference_present": bool(field(row, "reportUrl", "report_url", "pdfUrl", "pdf_url", "fileName", "file_name", "reportToken", "report_token")),
            "status": "catalogue_only",
            "source_event_match": "not_independently_verified",
        })
    return {"source": "reportList", "complete": False, "reports": inventory}
