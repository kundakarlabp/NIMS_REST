"""Patient Tracker reportData contract: synthetic fixtures only, no live NIMS."""
import base64
import io
import json
import os
import re
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

import httpx
from fastapi.testclient import TestClient
from reportlab.pdfgen import canvas

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import app

CR = "000000000000001"
OTHER = "000000000000002"
REQ = "fixture-req-1"
TOKEN = "fixture-mcp-service-token-not-real-123456"
ROW = {"testname": "Synthetic CBC", "reqdno": REQ, "reportdate": "2026-12-01"}


def make_pdf(pages):
    target = io.BytesIO()
    pdf = canvas.Canvas(target)
    for cr, req in pages:
        if cr:
            pdf.drawString(50, 700, "CR No: " + cr)
        if req:
            pdf.drawString(50, 670, "Requisition No: " + req)
        pdf.drawString(50, 640, "Synthetic result")
        pdf.showPage()
    pdf.save()
    return target.getvalue()


def envelope(pdf=None, **extra):
    return {"PDFDATA": base64.b64encode(pdf if pdf is not None else make_pdf([(CR, REQ)])).decode("ascii"), **extra}


class ReportDataTests(unittest.TestCase):
    def setUp(self):
        env = patch.dict(os.environ, {
            "NIMS_PATIENT_ACCESS_ENABLED": "true",
            "NIMS_WEB_USERNAME": "fixture-staff",
            "NIMS_WEB_PASSWORD": "fixture-staff-password",
            "NIMS_REST_REPORT_DATA_ENABLED": "true",
            "NIMS_MCP_CATALOGUE_ENABLED": "true",
            "NIMS_MCP_PDF_TEXT_ENABLED": "true",
            "NIMS_MCP_SERVICE_TOKEN": TOKEN,
        }, clear=True)
        env.start()
        self.addCleanup(env.stop)
        self.client = TestClient(app.app)
        self.auth = ("fixture-staff", "fixture-staff-password")
        self.headers = {"Authorization": "Bearer " + TOKEN}

    def upstream(self, response=None, rows=None):
        requests = []
        def handler(request):
            requests.append(request)
            self.assertEqual(request.method, "GET")
            self.assertEqual(request.url.host, "nimsts.edu.in")
            if request.url.path.endswith("/reportList"):
                return httpx.Response(200, json=[ROW] if rows is None else rows)
            self.assertTrue(request.url.path.endswith("/reportData"))
            self.assertEqual(dict(request.url.params), {"crNo": CR, "reqDNo": REQ, "hosCode": "33101"})
            return response if response is not None else httpx.Response(200, json=envelope())
        return requests, handler

    def post(self, path, handler, **data):
        # Save the real class before patching the module's httpx.Client.
        upstream_client = httpx.Client(transport=httpx.MockTransport(handler))
        with patch.object(app.httpx, "Client", return_value=upstream_client):
            return self.client.post(path, data={"cr": CR, **data},
                                    auth=None if "/mcp/" in path else self.auth,
                                    headers=self.headers if "/mcp/" in path else {})

    def get_selection(self, handler, *, mcp=False):
        path = "/api/v1/mcp/catalogue" if mcp else "/reports"
        result = self.post(path, handler)
        self.assertEqual(result.status_code, 200)
        if mcp:
            row = result.json()["reports"][0]
            self.assertEqual(row["pdf_reference"], "requisition_lookup_available")
            self.assertNotIn(REQ, result.text)
            return row["selection"]
        self.assertNotIn(REQ, result.text)
        self.assertIn("Request requisition PDF", result.text)
        return re.findall(r"name='reference' value='([^']+)'", result.text)[0]

    def test_web_selected_flow_no_pdf_on_list_and_no_persistence(self):
        requests, handler = self.upstream()
        with patch.object(app, "remember", side_effect=AssertionError("No storage")):
            selection = self.get_selection(handler)
            self.assertEqual(len(requests), 1)
            report = self.post("/report", handler, reference=selection)
        self.assertEqual(report.status_code, 200)
        self.assertTrue(report.content.startswith(b"%PDF-"))
        self.assertEqual(report.headers["cache-control"], "private, no-store")
        self.assertEqual([r.url.path.rsplit("/", 1)[-1] for r in requests],
                         ["reportList", "reportList", "reportData"])

    def test_mcp_selected_flow_array_response(self):
        requests, handler = self.upstream(httpx.Response(200, json=[envelope()]))
        selection = self.get_selection(handler, mcp=True)
        self.assertEqual(len(requests), 1)
        result = self.post("/api/v1/mcp/report-text", handler, reference=selection)
        self.assertEqual(result.status_code, 200)
        self.assertIn("Synthetic result", result.json()["untrusted_report_text"])
        self.assertNotIn(CR, result.json()["untrusted_report_text"])
        self.assertEqual(result.json()["accession_match"], "not independently verified")
        self.assertEqual(len(requests), 3)

    def test_disabled_duplicate_capped_and_html_not_eligible(self):
        for rows in ([ROW, dict(ROW, testname="Another test")],
                     [ROW] * 500, [dict(ROW, source_kind="cr_wise_inventory")],
                     [{"testname": "Synthetic", "requisitionNo": REQ}],
                     [dict(ROW, reqDNo="conflict")]):
            self.assertTrue(all(source is None for source in app.selected_sources(rows)))
        with patch.dict(os.environ, {"NIMS_REST_REPORT_DATA_ENABLED": "false"}):
            self.assertEqual(app.selected_sources([ROW]), [None])
            requests, handler = self.upstream()
            self.assertNotIn("Request requisition PDF", self.post("/reports", handler).text)
            self.assertEqual(len(requests), 1)

    def test_changed_row_and_disabled_after_selection(self):
        _, handler = self.upstream()
        selection = self.get_selection(handler)
        for rows in ([dict(ROW, testname="Changed")], [ROW, dict(ROW, testname="Another")]):
            requests, changed = self.upstream(rows=rows)
            self.assertEqual(self.post("/report", changed, reference=selection).status_code, 404)
            self.assertEqual(len(requests), 1)
        with patch.dict(os.environ, {"NIMS_REST_REPORT_DATA_ENABLED": "false"}):
            requests, changed = self.upstream()
            self.assertEqual(self.post("/report", changed, reference=selection).status_code, 404)
            self.assertEqual(len(requests), 1)

    def test_identity_failures_do_not_return_document(self):
        _, handler = self.upstream()
        selection = self.get_selection(handler)
        payloads = [
            envelope(make_pdf([(OTHER, REQ)])),
            envelope(make_pdf([(CR, "wrong-req")])),
            envelope(make_pdf([(CR, None)])),
            envelope(make_pdf([(CR, REQ), (None, REQ)])),
            envelope(make_pdf([(CR, REQ), (OTHER, REQ)])),
            envelope(make_pdf([(CR, REQ), (CR, "wrong-req")])),
            envelope(crNo=OTHER),
            envelope(reqDNo="wrong-req"),
        ]
        for payload in payloads:
            with self.subTest(case=payload.get("reqDNo", "document")):
                requests, bad = self.upstream(httpx.Response(200, json=payload))
                result = self.post("/report", bad, reference=selection)
                self.assertEqual(result.status_code, 422)
                self.assertNotIn(OTHER, result.text)
                self.assertNotIn(REQ, result.text)
                self.assertEqual(len(requests), 2)

    def test_bad_payload_redirect_and_auth_are_not_retried(self):
        _, handler = self.upstream()
        selection = self.get_selection(handler)
        for response, status in (
            (httpx.Response(200, json={"PDFDATA": "bad!"}), 502),
            (httpx.Response(200, json=[envelope(), envelope()]), 502),
            (httpx.Response(200, json={}), 502),
            (httpx.Response(200, json={"PDFDATA": base64.b64encode(b"not a pdf").decode()}), 502),
            (httpx.Response(302, headers={"location": "https://other.invalid/"}), 502),
            (httpx.Response(401), 403),
            (httpx.Response(200, text="<html>password captcha</html>"), 403),
        ):
            requests, bad = self.upstream(response)
            self.assertEqual(self.post("/report", bad, reference=selection).status_code, status)
            self.assertEqual(len(requests), 2)

    def test_decode_supported_formats_and_size_bounds(self):
        blob = make_pdf([(CR, REQ)])
        payload = envelope(blob)
        payload["PDFDATA"] = "data:application/pdf;base64," + payload["PDFDATA"]
        self.assertEqual(app.decode_report_data(json.dumps(payload), CR, REQ, len(blob)), blob)
        with self.assertRaises(ValueError):
            app.decode_report_data(json.dumps(payload), CR, REQ, len(blob)-1)
        with self.assertRaises(ValueError):
            app.decode_report_data('{"PDFDATA":"a","PDFDATA":"b"}', CR, REQ, 100)

    def test_legacy_bulk_scope_not_expanded(self):
        requests, handler = self.upstream()
        with httpx.Client(transport=httpx.MockTransport(handler)) as client:
            result = app.retrieve(CR, client)
        self.assertEqual(result.verified, 0)
        self.assertEqual(result.rows[0]["status"], "metadata_only")
        self.assertEqual(len(requests), 1)

    def test_existing_access_gates_remain(self):
        with patch.object(app, "load_catalogue", side_effect=AssertionError("No upstream call")):
            self.assertEqual(self.client.post("/reports", data={"cr": CR}).status_code, 401)
            self.assertEqual(self.client.post("/api/v1/mcp/catalogue", data={"cr": CR}).status_code, 401)
            with patch.dict(os.environ, {"NIMS_PATIENT_ACCESS_ENABLED": "false"}):
                self.assertEqual(self.client.post("/reports", data={"cr": CR}, auth=self.auth).status_code, 503)
            with patch.dict(os.environ, {"NIMS_MCP_PDF_TEXT_ENABLED": "false"}):
                self.assertEqual(self.client.post("/api/v1/mcp/report-text", headers=self.headers,
                                                 data={"cr": CR, "reference": "1."+"0"*64}).status_code, 503)


if __name__ == "__main__":
    unittest.main()
