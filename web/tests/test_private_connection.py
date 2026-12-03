"""Synthetic security and startup tests for the private NIMS Results connection."""
import sys
from pathlib import Path

from fastapi.testclient import TestClient

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from server import app

def test_preview_denies_private_lookup(monkeypatch):
    monkeypatch.setenv("NIMS_PATIENT_ACCESS_ENABLED", "false")
    monkeypatch.setenv("NIMS_CHATGPT_API_TOKEN", "synthetic-test-only-token-01234567890123456789")
    response = TestClient(app).post(
        "/api/v1/chatgpt/retrieve",
        json={"cr": "123456789012345"},
        headers={"Authorization": "Bearer synthetic-test-only-token-01234567890123456789"},
    )
    assert response.status_code == 503

def test_missing_connector_authorization_is_rejected(monkeypatch):
    monkeypatch.setenv("NIMS_PATIENT_ACCESS_ENABLED", "true")
    monkeypatch.setenv("NIMS_CHATGPT_API_TOKEN", "synthetic-test-only-token-01234567890123456789")
    response = TestClient(app).post(
        "/api/v1/chatgpt/retrieve", json={"cr": "123456789012345"}
    )
    assert response.status_code == 401

def test_authorized_synthetic_result(monkeypatch):
    import io
    import app as nims
    from reportlab.pdfgen import canvas
    buffer = io.BytesIO()
    page = canvas.Canvas(buffer)
    page.drawString(40, 700, "CR No: 123456789012345")
    page.drawString(40, 680, "Creatinine: 2.4 mg/dL")
    page.showPage()
    page.save()
    source_pdf = buffer.getvalue()
    row = {
        "index": 1, "title": "Creatinine", "status": "verified",
        "source_event_match": "not_independently_verified",
    }
    result = nims.Result(
        cr="123456789012345", rows=[row], verified=1,
        pdf=source_pdf, documents={1: source_pdf},
    )
    monkeypatch.setattr(nims, "retrieve", lambda cr, client: result)
    monkeypatch.setenv("NIMS_PATIENT_ACCESS_ENABLED", "true")
    monkeypatch.setenv("NIMS_CHATGPT_API_TOKEN", "synthetic-test-only-token-01234567890123456789")
    response = TestClient(app).post(
        "/api/v1/chatgpt/retrieve",
        json={"cr": "123456789012345"},
        headers={"Authorization": "Bearer synthetic-test-only-token-01234567890123456789"},
    )
    assert response.status_code == 200
    payload = response.json()
    assert payload["cr_verified_distinct_pdfs"] == 1
    assert payload["reports"][0]["source_event_match"] == "not_independently_verified"
    assert "Creatinine: 2.4 mg/dL" in payload["source_documents"][0]["pages"][0]["text"]
