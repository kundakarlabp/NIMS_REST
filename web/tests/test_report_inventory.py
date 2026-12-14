"""Regression: REST metadata is not an original report reference."""
import os
import sys
import unittest
from pathlib import Path
from unittest.mock import patch
from urllib.parse import parse_qs

import httpx

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import app
from test_selected_report import pdf_with_cr

CR = "000000000000001"
OTHER = "000000000000002"
FORM = """<form name="viewExternalInvFB" method="post"
 action="/HISInvestigationG5/new_investigation/viewcrnowisereportprocess.cnt">
 <input type="hidden" name="hmode" value="SHOWPATDETAILS">
 <input name="patCrNo"><input type="hidden" name="context" value="fixture">
 </form>"""

def html(cr=CR, token="opaque-fixture"):
    return f"""<p>CR No: {cr}</p><table><tr><td>Biochemistry</td><td>Creatinine</td>
      <td>S1/L1</td><td>01-Dec-2026</td><td>R1</td>
      <td><button onclick="return printReport('{token}');">View Report</button></td></tr></table>"""

class InventoryTests(unittest.TestCase):
    def setUp(self):
        env = patch.dict(os.environ, {"NIMS_CR_REPORT_INVENTORY_ENABLED": "true",
                                      "NIMS_WEB_PASSWORD": "synthetic-staff-pw"})
        env.start()
        self.addCleanup(env.stop)

    def test_metadata_then_real_row_then_verified_pdf(self):
        requests = []
        def upstream(request):
            requests.append(request)
            url = str(request.url)
            if "reportList" in url:
                return httpx.Response(200, json={"rows": [{"testname": "Creatinine", "reqdno": "order-only"}]})
            if "viewcrnowisereportprocess" in url:
                if request.method == "GET":
                    return httpx.Response(200, text=FORM, headers={"set-cookie": "fixture_session=1; Path=/; Secure"})
                self.assertEqual(parse_qs(request.content.decode()),
                                 {"context": ["fixture"], "hmode": ["SHOWPATDETAILS"], "patCrNo": [CR]})
                self.assertIn("fixture_session=1", request.headers.get("cookie", ""))
                return httpx.Response(200, text=html())
            if "PRINTREPORT" in url:
                self.assertEqual(request.url.params["fileName"], "opaque-fixture")
                self.assertIn("fixture_session=1", request.headers.get("cookie", ""))
                return httpx.Response(200, content=pdf_with_cr(CR))
            raise AssertionError("Unexpected destination")
        with httpx.Client(transport=httpx.MockTransport(upstream)) as client:
            rows, _, status = app.load_report_inventory(CR, client)
        self.assertEqual(status, "verified")
        self.assertEqual(len(rows), 2)
        self.assertIsNone(app.report_url(rows[1]))
        source = app.report_url(rows[0])
        stamp = int(app.time.time())
        reference = app.selected_report_ref(CR, rows[0], source, stamp)
        selected_client = httpx.Client(transport=httpx.MockTransport(upstream))
        with patch.object(app.httpx, "Client", return_value=selected_client):
            blob = app.fetch_selected_report(CR, reference)
        self.assertTrue(app.verify_pdf(blob, CR)[0])
        self.assertEqual(sum("PRINTREPORT" in str(r.url) for r in requests), 1)

    def test_bulk_workflow_does_not_expand_to_inventory(self):
        with patch.object(app, "load_catalogue", return_value=([{"testname": "CBC"}], False)), \
             patch.object(app, "load_html_inventory", side_effect=AssertionError("bulk must not call inventory")):
            result = app.retrieve(CR, None)
        self.assertEqual(result.verified, 0)
        self.assertEqual([row["status"] for row in result.rows], ["metadata_only"])

    def test_form_echo_and_wrong_patient_rejected(self):
        for body in (FORM.replace('name="patCrNo"', f'name="patCrNo" value="{CR}"'), html(OTHER)):
            with self.assertRaises(app.IdentityConflict):
                app.parse_report_inventory(body, CR)

    def test_external_ambiguous_or_missing_links_not_guessed(self):
        for token in ("https://invalid.example/secret", "../x"):
            row = app.parse_report_inventory(html(token=token), CR)[0]
            self.assertIsNone(app.report_url(row))
        body = html().replace("</button>", """</button><button onclick="printReport('other')">View Report</button>""")
        self.assertIsNone(app.report_url(app.parse_report_inventory(body, CR)[0]))

    def test_login_required_is_not_empty_success(self):
        with patch.object(app, "load_catalogue", return_value=([{"testname": "CBC"}], False)), \
             patch.object(app, "load_html_inventory", side_effect=PermissionError):
            rows, verified, status = app.load_report_inventory(CR, None)
        self.assertEqual(status, "nims_login_required")
        self.assertFalse(verified)
        self.assertEqual(len(rows), 1)

    def test_off_never_calls_html(self):
        with patch.dict(os.environ, {"NIMS_CR_REPORT_INVENTORY_ENABLED": "false"}), \
             patch.object(app, "load_catalogue", return_value=([], False)), \
             patch.object(app, "load_html_inventory", side_effect=AssertionError):
            self.assertEqual(app.load_report_inventory(CR, None), ([], False, "disabled"))

    def test_wrong_identity_blocks_rest_fallback(self):
        with patch.object(app, "load_catalogue", return_value=([{"testname": "CBC"}], False)), \
             patch.object(app, "load_html_inventory", side_effect=app.IdentityConflict):
            with self.assertRaises(app.IdentityConflict):
                app.load_report_inventory(CR, None)

if __name__ == "__main__":
    unittest.main()
