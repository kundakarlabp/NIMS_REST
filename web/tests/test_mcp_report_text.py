"""Synthetic end-to-end MCP invocation through ASGI and a generated original PDF."""
import asyncio
import json
import os
import sys
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

import httpx
from fastapi.testclient import TestClient

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import app
import rest_mcp
from test_selected_report import CR, OTHER_CR, ROWS, pdf_with_cr

TOKEN = "synthetic-service-token-for-tests-only"


class MCPPdfPathTest(unittest.TestCase):
    def setUp(self):
        env = patch.dict(os.environ, {
            "NIMS_PATIENT_ACCESS_ENABLED": "true",
            "NIMS_MCP_CATALOGUE_ENABLED": "true",
            "NIMS_MCP_SERVICE_TOKEN": TOKEN,
        }, clear=True)
        env.start()
        self.addCleanup(env.stop)
        self.client = TestClient(app.app)
        outer = self

        class Loopback:
            def __init__(self, **options):
                assert options.get("follow_redirects") is False
                assert options.get("trust_env") is False

            def __enter__(self):
                return self

            def __exit__(self, *_args):
                return False

            def post(self, url, **kwargs):
                assert url.startswith("http://127.0.0.1:8000/api/v1/mcp/")
                return outer.client.post(url.removeprefix("http://127.0.0.1:8000"), **kwargs)

        adapter = patch.object(rest_mcp, "httpx", SimpleNamespace(Client=Loopback, HTTPError=httpx.HTTPError))
        source = patch.object(app, "load_catalogue", return_value=(ROWS, True))
        for p in (adapter, source):
            p.start()
            self.addCleanup(p.stop)

    def call_tool(self, name, args):
        raw = asyncio.run(rest_mcp.mcp.call_tool(name, args))
        if isinstance(raw, tuple):
            return raw[1].get("result", raw[1])
        if isinstance(raw, dict):
            return raw.get("result", raw)
        return json.loads(raw[0].text)

    def test_default_off_returns_no_selector_and_never_retrieves_pdf(self):
        with patch.object(app, "get_nims", side_effect=AssertionError("unexpected PDF request")):
            result = self.call_tool("lookup_report_catalogue", {"cr": CR})
            self.assertNotIn("selection", result["reports"][0])
            result = self.call_tool("read_verified_report_text", {"cr": CR, "selection": "1." + "a"*64})
            self.assertEqual(result["status"], "disabled")
            rejected = self.client.post("/api/v1/mcp/report-text", data={"cr": CR, "reference": "1."+"a"*64},
                                        headers={"Authorization": "Bearer " + TOKEN})
            self.assertEqual(rejected.status_code, 503)

    def test_catalogue_to_cli_mcp_to_verified_pdf_text(self):
        with patch.dict(os.environ, {"NIMS_MCP_PDF_TEXT_ENABLED": "true"}):
            with patch.object(app, "get_nims", return_value=pdf_with_cr(CR)) as upstream:
                result = self.call_tool("lookup_report_catalogue", {"cr": CR})
                upstream.assert_not_called()
                ref = result["reports"][0]["selection"]
                self.assertNotIn("synthetic-cbc.PDF", str(result))
                signed = self.call_tool("read_verified_report_text", {"cr": CR, "selection": ref})
                self.assertEqual(signed["status"], "ok")
                self.assertIn("[CR removed]", signed["untrusted_report_text"])
                self.assertEqual(signed["accession_match"], "not independently verified")
                upstream.assert_called_once()

    def test_different_cr_and_wrong_patient_source_fail_closed(self):
        with patch.dict(os.environ, {"NIMS_MCP_PDF_TEXT_ENABLED": "true"}):
            ref = self.call_tool("lookup_report_catalogue", {"cr": CR})["reports"][0]["selection"]
            with patch.object(app, "get_nims", return_value=pdf_with_cr(OTHER_CR)) as upstream:
                wrong = self.call_tool("read_verified_report_text", {"cr": OTHER_CR, "selection": ref})
                self.assertEqual(wrong["status"], "selection_changed")
                upstream.assert_not_called()
                wrong = self.call_tool("read_verified_report_text", {"cr": CR, "selection": ref})
                self.assertEqual(wrong["status"], "identity_unverified_or_unsupported_pdf")
                self.assertNotIn("untrusted_report_text", wrong)


if __name__ == "__main__":
    unittest.main()
