import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from source_mapping import normalize_custom_sheet, normalize_report_catalogue

CR = "000000000000000"


def capture():
    return {
        "crNo": CR, "status": 1,
        "groups": [
            {"testName": "Renal function", "rows": [
                {"parameterName": "Creatinine", "unit": "mg/dL", "refRange": "0.6-1.2",
                 "valuesByDate": {"01-Nov-2026": "2.4", "02-Nov-2026": 0},
                 "flagsByDate": {"01-Nov-2026": "H"}}
            ]},
            {"testName": "Blood culture", "rows": [
                {"parameterName": "Result", "valuesByDate": {
                    "01-Nov-2026": "Growth of E. coli\nS: meropenem\nR: ceftriaxone"}},
                {"parameterName": "Result", "valuesByDate": {
                    "01-Nov-2026": "No growth"}}
            ]}
        ]
    }


def test_structured_cells_keep_value_unit_flag_and_source_date():
    out = normalize_custom_sheet(capture(), CR)
    assert not out["complete"]
    rows = out["observations"]
    assert len(rows) == 4
    assert rows[0]["source_date"] == "2026-11-01"
    assert rows[0]["date_semantics"] == "custom_sheet_source_date"
    assert rows[0]["source_flag"] == "H"
    assert rows[0]["unit"] == "mg/dL"
    assert rows[0]["reference_range"] == "0.6-1.2"
    assert rows[1]["value"] == "0"
    assert "R: ceftriaxone" in rows[2]["value"]
    assert rows[2]["row_index"] != rows[3]["row_index"]
    assert rows[3]["value"] == "No growth"
    assert all("reported_date" not in row and "collection_date" not in row for row in rows)


def test_wrong_or_unconfirmed_cr_rejected():
    wrong = capture()
    wrong["crNo"] = "1" * 15
    with pytest.raises(ValueError, match="mismatch"):
        normalize_custom_sheet(wrong, CR)
    wrong.pop("crNo")
    with pytest.raises(ValueError, match="not independently confirmed"):
        normalize_custom_sheet(wrong, CR)


def test_catalogue_requisition_is_neither_accession_nor_pdf():
    out = normalize_report_catalogue([
        {"TESTNAME": "Blood culture", "REQDNO": "REQ-123", "REPORTDATE": "2026-11-01"},
        {"testname": "CBC", "reqdno": "REQ-456", "reportdate": "2026-11-01",
         "crNo": CR, "labNo": "LAB-8", "fileName": "synthetic.pdf"},
    ], CR)
    first, second = out["reports"]
    assert first["requisition_number"] == "REQ-123"
    assert first["lab_number"] == ""
    assert not first["pdf_reference_present"]
    assert not first["source_cr_confirmed"]
    assert second["lab_number"] == "LAB-8"
    assert second["source_cr_confirmed"]
    assert second["pdf_reference_present"]
    assert all(row["status"] == "catalogue_only" for row in out["reports"])
    assert all("url" not in row for row in out["reports"])


def test_catalogue_explicit_mismatch_rejected():
    with pytest.raises(ValueError, match="mismatch"):
        normalize_report_catalogue([{"testname": "CBC", "crNo": "1" * 15}], CR)


def test_unexpected_cells_fail_not_invent():
    payload = capture()
    payload["groups"][0]["rows"][0]["valuesByDate"]["03-Nov-2026"] = {"value": 1}
    with pytest.raises(ValueError, match="Unsupported clinical cell"):
        normalize_custom_sheet(payload, CR)
