import sys
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import longitudinal as service


@pytest.fixture
def client(monkeypatch, tmp_path):
    monkeypatch.setenv("NIMS_RESULTS_MODE", "demo")
    monkeypatch.setenv("NIMS_RESULTS_DB", str(tmp_path / "demo.db"))
    return TestClient(service.app)


def test_refresh_persists_and_deduplicates(client):
    data = {"cr": service.DEMO_CR}
    first = client.post("/api/results/refresh", json=data)
    assert first.status_code == 200
    assert first.json()["latest_added"] == 2
    again = client.post("/api/results/refresh", json=data).json()
    assert again["latest_added"] == 0
    assert again["retained_revisions"] == 2
    assert client.post("/api/results/read", json=data).json()["reports"] == again["reports"]


def test_demo_cannot_fetch_other_cr(client):
    assert client.post("/api/results/refresh", json={"cr": "1" * 15}).status_code == 503


def test_disabled_default(client, monkeypatch):
    monkeypatch.delenv("NIMS_RESULTS_MODE")
    assert client.post("/api/results/read", json={"cr": service.DEMO_CR}).status_code == 503


def test_approved_requires_auth_and_cr_scope(client, monkeypatch):
    monkeypatch.setenv("NIMS_RESULTS_MODE", "approved")
    monkeypatch.setenv("NIMS_RESULTS_ACCESS_TOKEN", "t" * 40)
    monkeypatch.setenv("NIMS_RESULTS_ALLOWED_CRS", "1" * 15)
    assert client.post("/api/results/read", json={"cr": "1" * 15}).status_code == 401
    assert client.post("/api/results/read", json={"cr": "2" * 15},
                       headers={"Authorization": "Bearer " + "t" * 40}).status_code == 403


def test_wrong_patient_no_write(client, monkeypatch):
    bundle = service.fetch_bundle(service.DEMO_CR).model_copy(update={"cr": "2" * 15})
    monkeypatch.setattr(service, "fetch_bundle", lambda cr: bundle)
    assert client.post("/api/results/refresh", json={"cr": service.DEMO_CR}).status_code == 502
    assert client.post("/api/results/read", json={"cr": service.DEMO_CR}).json()["reports"] == []


def test_partial_amendment_retains_other_reports(client, monkeypatch):
    cr = service.DEMO_CR
    body = {"cr": cr}
    client.post("/api/results/refresh", json=body)
    initial = service.fetch_bundle(cr)
    amended = initial.reports[0].model_copy(update={"revision": 2, "status": "amended"})
    bundle = service.Bundle(cr=cr, complete=False, reports=[amended])
    monkeypatch.setattr(service, "fetch_bundle", lambda cr: bundle)
    result = client.post("/api/results/refresh", json=body).json()
    assert not result["latest_source_complete"]
    assert result["retained_revisions"] == 3
    assert len(result["reports"]) == 2
    assert any(r["revision"] == 2 for r in result["reports"])


def test_revision_conflict_rolls_back(client, monkeypatch):
    cr = service.DEMO_CR
    client.post("/api/results/refresh", json={"cr": cr})
    bundle = service.fetch_bundle(cr)
    conflict = bundle.reports[0].model_copy(update={"title": "Conflicting"})
    new = bundle.reports[1].model_copy(update={"revision": 2})
    monkeypatch.setattr(service, "fetch_bundle", lambda cr: service.Bundle(
        cr=cr, complete=True, reports=[new, conflict]))
    assert client.post("/api/results/refresh", json={"cr": cr}).status_code == 502
    assert client.post("/api/results/read", json={"cr": cr}).json()["retained_revisions"] == 2


def test_no_store_and_validation(client):
    response = client.post("/api/results/read", json={"cr": "invalid"})
    assert response.status_code == 422
    assert response.headers["cache-control"] == "private, no-store"


def test_source_capture_round_trip_keeps_metadata_and_values_separate(client, monkeypatch):
    cr = service.DEMO_CR
    capture = {
        "crNo": cr, "status": "1",
        "groups": [{"testName": "Blood culture", "rows": [
            {"parameterName": "Result", "valuesByDate": {
                "01-Dec-2026": "Synthetic growth\nS: meropenem\nR: ceftriaxone"}}
        ]}]
    }
    bundle = service.Bundle(
        cr=cr, complete=False, reports=[], custom_sheet_capture=capture,
        report_list_capture=[{"testname": "Blood culture", "reqdno": "REQ-1",
                              "reportdate": "2026-12-01"}],
    )
    monkeypatch.setattr(service, "fetch_bundle", lambda _cr: bundle)
    response = client.post("/api/results/refresh", json={"cr": cr})
    assert response.status_code == 200
    result = response.json()
    assert result["reports"] == []
    evidence = result["latest_source_captures"]
    observation = evidence["custom_sheet"]["observations"][0]
    assert observation["source_date"] == "2026-12-01"
    assert observation["date_semantics"] == "custom_sheet_source_date"
    assert "R: ceftriaxone" in observation["value"]
    catalogue = evidence["report_catalogue"]["reports"][0]
    assert catalogue["requisition_number"] == "REQ-1"
    assert catalogue["lab_number"] == ""
    assert not catalogue["source_cr_confirmed"]
    assert catalogue["status"] == "catalogue_only"
    assert client.post("/api/results/read", json={"cr": cr}).json()["latest_source_captures"] == evidence


def test_invalid_capture_does_not_commit_new_sync(client, monkeypatch):
    cr = service.DEMO_CR
    initial = client.post("/api/results/refresh", json={"cr": cr}).json()
    bundle = service.fetch_bundle(cr).model_copy(update={
        "custom_sheet_capture": {"crNo": "1" * 15, "groups": []}
    })
    monkeypatch.setattr(service, "fetch_bundle", lambda _cr: bundle)
    assert client.post("/api/results/refresh", json={"cr": cr}).status_code == 502
    assert client.post("/api/results/read", json={"cr": cr}).json() == initial


def test_latest_capture_not_silently_carried_forward(client, monkeypatch):
    cr = service.DEMO_CR
    bundle = service.fetch_bundle(cr)
    with_capture = bundle.model_copy(update={
        "report_list_capture": [{"testname": "CBC", "reqdno": "SYNTHETIC"}]
    })
    monkeypatch.setattr(service, "fetch_bundle", lambda _cr: with_capture)
    assert client.post("/api/results/refresh", json={"cr": cr}).json()["latest_source_captures"]
    monkeypatch.setattr(service, "fetch_bundle", lambda _cr: bundle)
    assert client.post("/api/results/refresh", json={"cr": cr}).json()["latest_source_captures"] == {}
