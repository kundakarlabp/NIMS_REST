import io
import json
import os
import sys
import time
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

import httpx
import pytest
from fastapi.testclient import TestClient
from pypdf import PdfReader
from reportlab.pdfgen import canvas

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import app as nims

CR = "123456789012345"
WRONG_CR = "999999999999999"

def make_pdf(cr=CR, *, with_cr=True):
    stream = io.BytesIO()
    page = canvas.Canvas(stream)
    if with_cr:
        page.drawString(40, 740, "CR No: " + cr)
    page.drawString(40, 700, "Creatinine: 2.4 mg/dL")
    page.showPage()
    page.save()
    return stream.getvalue()

def client_for(rows, pdfs=None, *, patient_cr=None, visited=None):
    pdfs = pdfs or {}
    def response(request):
        url = str(request.url)
        if visited is not None:
            visited.append(url)
        if "/HBIMS/services/restful/invService/reportList" in url:
            obj = {"data": {"reportList": rows}}
            if patient_cr:
                obj["patientDetails"] = {"crNo": patient_cr}
            return httpx.Response(200, json=obj)
        if "PRINTREPORT" in url:
            token = parse_qs(urlsplit(url).query).get("fileName", [""])[0]
            return httpx.Response(200, content=pdfs[token]) if token in pdfs else httpx.Response(404)
        return httpx.Response(404)
    return httpx.Client(transport=httpx.MockTransport(response))

def test_nested_mixed_case_rest_and_partial_pdf_merge():
    records = [
        {"TESTNAME": "CBC", "REPORTDATE": "2026-11-10", "fileName": "cbc.pdf"},
        {"testname": "Blood culture", "REQDNO": "R-55", "reportdate": "2026-11-11"},
    ]
    with client_for(records, {"cbc.pdf": make_pdf()}) as client:
        result = nims.retrieve(CR, client)
    assert len(result.rows) == 2
    assert result.verified == 1
    assert result.rows[0]["status"] == "verified"
    assert result.rows[1]["status"] == "metadata_only"
    assert not result.complete
    assert len(PdfReader(io.BytesIO(result.pdf)).pages) == 1

def test_wrong_patient_in_rest_catalogue_stops():
    with client_for([{"testname": "CBC"}], patient_cr=WRONG_CR) as client:
        with pytest.raises(ValueError, match="Conflicting patient CR"):
            nims.retrieve(CR, client)

def test_wrong_patient_pdf_never_merged():
    with client_for([{"testname": "CBC", "fileName": "bad.pdf"}],
                    {"bad.pdf": make_pdf(WRONG_CR)}) as client:
        result = nims.retrieve(CR, client)
    assert result.rows[0]["status"] == "wrong_patient"
    assert result.verified == 0
    assert not result.pdf

def test_unverifiable_pdf_remains_excluded():
    with client_for([{"testname": "CBC", "fileName": "unclear.pdf"}],
                    {"unclear.pdf": make_pdf(with_cr=False)}) as client:
        result = nims.retrieve(CR, client)
    assert result.rows[0]["status"] == "identity_unverified"

def test_duplicate_original_is_not_fetched_or_merged_twice():
    visited = []
    with client_for([{"testname": "CBC", "fileName": "one.pdf"},
                     {"testname": "CBC copy", "fileName": "one.pdf"}],
                    {"one.pdf": make_pdf()}, visited=visited) as client:
        result = nims.retrieve(CR, client)
    assert result.verified == 1
    assert result.rows[1]["status"] == "duplicate_source"
    assert len([url for url in visited if "PRINTREPORT" in url]) == 1
    assert len(PdfReader(io.BytesIO(result.pdf)).pages) == 1

def test_rejects_off_host_redirect_before_following():
    visited = []
    def redirect(request):
        visited.append(str(request.url))
        return httpx.Response(302, headers={"Location": "https://other.example/patient.pdf"})
    with httpx.Client(transport=httpx.MockTransport(redirect)) as client:
        with pytest.raises(ValueError, match="off approved hosts"):
            nims.get_nims(client, nims.LIST_URL, 100)
    assert len(visited) == 1

def test_only_fixed_nims_pdf_path_and_safe_tokens():
    assert nims.report_url({"fileName": "../secrets"}) is None
    assert nims.report_url({"reportUrl": "https://other.example/patient.pdf"}) is None
    assert nims.report_url({"reportUrl": "https://www.nimsts.edu.in/other?fileName=test.pdf&hmode=PRINTREPORT"}) is None
    assert nims.report_url({"fileName": "safe.pdf"}).endswith("fileName=safe.pdf")

def test_web_fails_closed_without_staff_access(monkeypatch):
    monkeypatch.setenv("NIMS_PATIENT_ACCESS_ENABLED", "true")
    monkeypatch.delenv("NIMS_WEB_USERNAME", raising=False)
    monkeypatch.delenv("NIMS_WEB_PASSWORD", raising=False)
    client = TestClient(nims.app)
    assert client.get("/").status_code == 503
    monkeypatch.setenv("NIMS_WEB_USERNAME", "clinician")
    monkeypatch.setenv("NIMS_WEB_PASSWORD", "synthetic-long-password")
    assert client.get("/").status_code == 401
    ok = client.get("/", auth=("clinician", "synthetic-long-password"))
    assert ok.status_code == 200
    assert "no-store" in ok.headers["cache-control"]

def test_fetch_and_authenticated_pdf_download(monkeypatch):
    monkeypatch.setenv("NIMS_PATIENT_ACCESS_ENABLED", "true")
    monkeypatch.setenv("NIMS_WEB_USERNAME", "clinician")
    monkeypatch.setenv("NIMS_WEB_PASSWORD", "synthetic-long-password")
    monkeypatch.delenv("GOOGLE_APPLICATION_CREDENTIALS", raising=False)
    monkeypatch.delenv("NIMS_DRIVE_PARENT_FOLDER_ID", raising=False)
    monkeypatch.setattr(nims, "retrieve", lambda cr, client: nims.Result(
        cr=cr, rows=[{"index": 1, "title": "CBC", "date": "2026-11-10", "reqdno": "REQ-1", "status": "verified"}],
        verified=1, pdf=make_pdf(), documents={1: make_pdf()}
    ))
    client = TestClient(nims.app)
    auth = ("clinician", "synthetic-long-password")
    resp = client.post("/fetch", data={"cr": CR}, auth=auth)
    assert resp.status_code == 200
    assert "Download combined original PDFs" in resp.text
    import re
    token = re.search(r"/download/([A-Za-z0-9_-]+)", resp.text).group(1)
    assert client.get("/download/" + token).status_code == 401
    document = client.get("/download/" + token, auth=auth)
    assert document.status_code == 200
    assert document.content.startswith(b"%PDF-")
    assert "no-store" in document.headers["cache-control"]

def test_preview_mode_blocks_patient_data_even_when_credentials_are_set(monkeypatch):
    monkeypatch.setenv("NIMS_PATIENT_ACCESS_ENABLED", "false")
    monkeypatch.setenv("NIMS_WEB_USERNAME", "clinician")
    monkeypatch.setenv("NIMS_WEB_PASSWORD", "synthetic-long-password")
    def fail_if_called(*args, **kwargs):
        raise AssertionError("NIMS retrieval must never run in preview mode")
    monkeypatch.setattr(nims, "retrieve", fail_if_called)
    client = TestClient(nims.app)
    home = client.get("/")
    assert home.status_code == 200
    assert "Preview mode" in home.text
    assert "disabled" in home.text
    assert "no-store" in home.headers["cache-control"]
    resp = client.post("/fetch", data={"cr": CR},
                       auth=("clinician", "synthetic-long-password"))
    assert resp.status_code == 503
    assert "disabled" in resp.json()["detail"]
    download = client.get("/download/synthetic", auth=("clinician", "synthetic-long-password"))
    assert download.status_code == 503

def test_preview_mode_is_default_off(monkeypatch):
    monkeypatch.delenv("NIMS_PATIENT_ACCESS_ENABLED", raising=False)
    assert nims.patient_access_enabled() is False
    monkeypatch.setenv("NIMS_PATIENT_ACCESS_ENABLED", "TRUE")
    assert nims.patient_access_enabled() is True


def test_mapping_preserves_requisition_and_distinct_source_dates():
    records = [{
        "TESTNAME": "Blood Culture", "REQDNO": "R-55",
        "reportdate": "2026-11-14", "collectionDate": "2026-11-12",
        "labNo": "LAB-19", "specimen": "Blood",
    }]
    with client_for(records) as client:
        result = nims.retrieve(CR, client)
    row = result.rows[0]
    assert row["reqdno"] == "R-55"
    assert row["lab_number"] == "LAB-19"
    assert row["reported_date"] == "2026-11-14"
    assert row["collection_date"] == "2026-11-12"
    assert row["specimen"] == "Blood"
    assert row["status"] == "metadata_only"
    assert result.verified == 0
    assert not result.complete


def test_url_encoding_of_opaque_report_filenames_and_no_invention():
    from urllib.parse import parse_qs, urlsplit
    url = nims.report_url({"fileName": "report 1+2.pdf"})
    assert parse_qs(urlsplit(url).query)["fileName"] == ["report 1+2.pdf"]
    assert nims.report_url({"reqdno": "REQ-9"}) is None
    assert nims.report_url({"fileName": "report/one.pdf"}) is None
    assert nims.report_url({"fileName": "report%2Fone.pdf"}) is None
    assert nims.report_url({"reportUrl": "https://evil.invalid/abc.pdf"}) is None


def test_original_pdf_download_and_machine_readable_inventory(monkeypatch):
    monkeypatch.setenv("NIMS_PATIENT_ACCESS_ENABLED", "true")
    monkeypatch.setenv("NIMS_WEB_USERNAME", "clinician")
    monkeypatch.setenv("NIMS_WEB_PASSWORD", "synthetic-long-password")
    with client_for([
        {"testname": "CBC", "reqdno": "REQ-101", "fileName": "cbc.pdf"},
        {"testname": "CBC duplicate", "reqdno": "REQ-102", "fileName": "cbc.pdf"},
        {"testname": "Fungal smear", "reqdno": "REQ-103"},
    ], {"cbc.pdf": make_pdf()}) as mock_client:
        expected = nims.retrieve(CR, mock_client)
    assert expected.rows[1]["duplicate_of"] == 1
    assert expected.verified == 1
    assert not expected.complete
    monkeypatch.setattr(nims, "retrieve", lambda cr, client: expected)
    client = TestClient(nims.app)
    auth = ("clinician", "synthetic-long-password")
    response = client.post("/api/v1/fetch", data={"cr": CR}, auth=auth)
    assert response.status_code == 200
    data = response.json()
    assert data["catalogue_rows"] == 3
    assert data["cr_verified_distinct_pdfs"] == 1
    assert not data["coverage_complete_relative_to_catalogue"]
    assert data["reports"][0]["reqdno"] == "REQ-101"
    assert data["reports"][1]["download_path"] == data["reports"][0]["download_path"]
    assert "download_path" not in data["reports"][2]
    assert CR not in response.text
    assert "fileName" not in response.text
    assert "no-store" in response.headers["cache-control"]
    direct = data["reports"][0]["download_path"]
    assert client.get(direct).status_code == 401
    original = client.get(direct, auth=auth)
    assert original.status_code == 200
    assert original.content == expected.documents[1]
    assert client.get(direct.replace("/report/1", "/report/3"), auth=auth).status_code == 404
    combined = client.get(data["combined_download_path"], auth=auth)
    assert combined.status_code == 200
    assert len(PdfReader(io.BytesIO(combined.content)).pages) == 1


def test_preview_blocks_json_and_individual_pdf_download(monkeypatch):
    monkeypatch.setenv("NIMS_PATIENT_ACCESS_ENABLED", "false")
    client = TestClient(nims.app)
    assert client.post("/api/v1/fetch", data={"cr": CR}).status_code == 503
    assert client.get("/download/opaque/report/1").status_code == 503


def test_pdf_token_expires(monkeypatch):
    result = nims.Result(
        cr=CR,
        rows=[{"index": 1, "title": "CBC", "date": "2026-11-10", "status": "verified"}],
        verified=1,
        documents={1: make_pdf()},
    )
    token = nims.remember(result)
    original = nims.downloads[token]
    monkeypatch.setattr(nims.time, "monotonic", lambda: original[0] + 901)
    with pytest.raises(nims.HTTPException) as exc:
        nims.stored_result(token)
    assert exc.value.status_code == 404
