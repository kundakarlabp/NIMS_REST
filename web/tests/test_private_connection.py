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
