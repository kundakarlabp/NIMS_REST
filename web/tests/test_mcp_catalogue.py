"""Regression checks for the protected, catalogue-only MCP route."""
import os
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

import httpx
from fastapi.testclient import TestClient

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import app

CR = "000000000000001"
TOKEN = "test-token-for-mocked-catalogue-only"
ROUTE = "/api/v1/mcp/catalogue"


class CatalogueRouteTest(unittest.TestCase):
    def setUp(self):
        env = patch.dict(os.environ, {
            "NIMS_PATIENT_ACCESS_ENABLED": "true",
            "NIMS_MCP_CATALOGUE_ENABLED": "true",
            "NIMS_MCP_SERVICE_TOKEN": TOKEN,
        }, clear=True)
        env.start()
        self.addCleanup(env.stop)
        self.client = TestClient(app.app)
        self.headers = {"Authorization": "Bearer " + TOKEN}

    def post(self, cr=CR):
        return self.client.post(ROUTE, data={"cr": cr}, headers=self.headers)

    def test_default_off_and_invalid_request_do_not_contact_nims(self):
        with patch.object(app, "get_nims", side_effect=AssertionError("unexpected request")):
            self.assertEqual(self.post("invalid").status_code, 422)
            self.assertEqual(self.client.post(ROUTE, data={"cr": CR}).status_code, 401)
            with patch.dict(os.environ, {"NIMS_MCP_CATALOGUE_ENABLED": "false"}):
                self.assertEqual(self.post().status_code, 503)
            with patch.dict(os.environ, {"NIMS_PATIENT_ACCESS_ENABLED": "false"}):
                self.assertEqual(self.post().status_code, 503)

    def test_single_catalogue_fetch_and_no_pdf_or_identifiers(self):
        fake = b'{"rows":[{"testname":"Synthetic result","reqdno":"secret-req","reportdate":"12-12-2026","url":"ignore"}]}'
        with patch.object(app, "get_nims", return_value=fake) as upstream, patch.object(
            app, "remember", side_effect=AssertionError("unexpected storage")
        ), patch.object(app, "verify_pdf", side_effect=AssertionError("unexpected PDF processing")):
            answer = self.post()
        self.assertEqual(answer.status_code, 200)
        self.assertEqual(upstream.call_count, 1)
        self.assertEqual(answer.headers["cache-control"], "private, no-store")
        self.assertEqual(answer.json()["catalogue_cr_evidence"], "no CR returned")
        self.assertEqual(answer.json()["reports"][0]["test"], "Synthetic result")
        self.assertNotIn("secret-req", answer.text)
        self.assertNotIn("download", answer.text)

    def test_pdf_reference_is_reported_without_download_or_token(self):
        payload = b'{"rows":[{"testname":"CBC","fileName":"private-CBC.PDF"},{"testname":"Culture","reqdno":"metadata-only"},{"testname":"LFT","reportUrl":"https://example.invalid/external.pdf"}]}'
        with patch.object(app, "get_nims", return_value=payload) as upstream:
            response = self.post()
        self.assertEqual(upstream.call_count, 1)
        self.assertEqual([r["pdf_reference"] for r in response.json()["reports"]],
                         ["source_reference_present", "not_returned_by_rest", "not_returned_by_rest"])
        for private in ("private-CBC", "metadata-only", "example.invalid"):
            self.assertNotIn(private, response.text)

    def test_conflicting_cr_and_upstream_error_fail_closed(self):
        for failure in (b'{"crno":"000000000000002","rows":[{"testname":"Synthetic"}]}',
                        httpx.ConnectError("private network detail")):
            with patch.object(app, "get_nims", side_effect=[failure]):
                answer = self.post()
            self.assertEqual(answer.status_code, 502)
            self.assertNotIn("private network detail", answer.text)

    def test_exact_cr_evidence_and_explicit_catalogue_truncation(self):
        with patch.object(app, "load_catalogue", return_value=([{"testname":"Synthetic"}]*500, True)):
            result = self.post().json()
        self.assertEqual(result["catalogue_cr_evidence"], "matched")
        self.assertEqual(len(result["reports"]), 50)
        self.assertTrue(result["truncated"])
        self.assertTrue(result["catalogue_may_be_capped"])


if __name__ == "__main__":
    unittest.main()
