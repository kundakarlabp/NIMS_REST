"""Local regression checks of deployment diagnostics and non-disclosing errors."""
import hashlib
import os
import sys
from pathlib import Path
from unittest.mock import patch

import httpx
from fastapi.testclient import TestClient

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import app


def test_health_fingerprint_is_source_bound_and_never_queries_hospital():
    data = Path(app.__file__).read_bytes()
    expected = hashlib.sha1(b"blob " + str(len(data)).encode("ascii") + b"\0" + data,
                            usedforsecurity=False).hexdigest()
    with patch.object(app, "get_nims", side_effect=AssertionError("No hospital call")):
        result = TestClient(app.app).get("/health")
    assert result.status_code == 200
    assert result.json() == {
        "status": "ok",
        "scope": "process_liveness_only",
        "app_source_git_blob": expected,
        "retrieval_contract": "selected-rest-reportdata-v1",
        "clinical_retrieval_verified": False,
    }
    assert result.headers["cache-control"] == "private, no-store"


def test_invalid_form_error_does_not_echo_input_and_is_not_cached():
    with patch.dict(os.environ, {"NIMS_PATIENT_ACCESS_ENABLED": "true",
                                 "NIMS_WEB_USERNAME": "staff",
                                 "NIMS_WEB_PASSWORD": "fixture-password"}, clear=True):
        result = TestClient(app.app).post("/report", data={"cr": "private-fixture"},
                                          auth=("staff", "fixture-password"))
    assert result.status_code == 422
    assert result.json() == {"detail": "Invalid request parameters"}
    assert "private-fixture" not in result.text
    assert result.headers["cache-control"] == "private, no-store"


def test_upstream_error_does_not_echo_url():
    with patch.dict(os.environ, {"NIMS_PATIENT_ACCESS_ENABLED": "true",
                                 "NIMS_WEB_USERNAME": "staff",
                                 "NIMS_WEB_PASSWORD": "fixture-password"}, clear=True), \
            patch.object(app, "retrieve", side_effect=httpx.ConnectError("private-upstream-url")):
        result = TestClient(app.app).post("/fetch", data={"cr": "000000000000001"},
                                          auth=("staff", "fixture-password"))
    assert "private-upstream-url" not in result.text
    assert "NIMS retrieval failed" in result.text
    assert result.headers["cache-control"] == "private, no-store"


def test_disabled_routes_do_not_cache_errors():
    with patch.dict(os.environ, {}, clear=True):
        result = TestClient(app.app).post("/reports", data={"cr": "000000000000001"})
    assert result.status_code == 503
    assert result.headers["cache-control"] == "private, no-store"
