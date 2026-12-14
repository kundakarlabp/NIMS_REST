import io
import os
import re
import sys
import time
import unittest
from pathlib import Path
from unittest.mock import patch

from fastapi.testclient import TestClient
from reportlab.pdfgen import canvas

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import app

CR = "000000000000001"
OTHER_CR = "000000000000002"
ROWS = [{"testname": "CBC", "fileName": "synthetic-cbc.PDF"},
        {"testname": "LFT", "fileName": "synthetic-chem.PDF"},
        {"testname": "Culture", "reqdno": "not-a-PDF-reference"}]


def pdf_with_cr(cr):
    out = io.BytesIO()
    pdf = canvas.Canvas(out)
    pdf.drawString(60, 700, "CR No: " + cr)
    pdf.save()
    return out.getvalue()


class SelectedReportTests(unittest.TestCase):
    def setUp(self):
        env = patch.dict(os.environ, dict(NIMS_PATIENT_ACCESS_ENABLED="true",
                                      NIMS_WEB_USERNAME="test_staff",
                                      NIMS_WEB_PASSWORD="synthetic-long-staff-pw"), clear=True)
        env.start()
        self.addCleanup(env.stop)
        self.client = TestClient(app.app)
        self.auth = ("test_staff", "synthetic-long-staff-pw")

    def list_ref(self):
        with patch.object(app, "load_catalogue", return_value=(ROWS, False)), patch.object(
            app, "get_nims", side_effect=AssertionError("No PDF fetch during list")
        ):
            r = self.client.post("/reports", data={"cr": CR}, auth=self.auth)
        self.assertEqual(r.status_code, 200)
        self.assertIn("No PDF reference in REST", r.text)
        self.assertNotIn("synthetic-cbc", r.text)
        self.assertNotIn("not-a-PDF-reference", r.text)
        matches = re.findall(r"name='reference' value='([^']+)'", r.text)
        self.assertEqual(len(set(matches)), 2)
        return matches[0]

    def open_ref(self, ref, cr=CR):
        return self.client.post("/report", data={"cr": cr, "reference": ref}, auth=self.auth)

    def test_downloads_only_selected_original_and_verifies_patient(self):
        ref = self.list_ref()
        with patch.object(app, "load_catalogue", return_value=(list(reversed(ROWS)), True)), patch.object(
            app, "get_nims", return_value=pdf_with_cr(CR)
        ) as download:
            r = self.open_ref(ref)
        self.assertEqual(r.status_code, 200)
        self.assertEqual(r.headers["content-type"], "application/pdf")
        self.assertEqual(r.headers["cache-control"], "private, no-store")
        self.assertEqual(download.call_count, 1)
        self.assertIn("synthetic-cbc.PDF", download.call_args.args[1])

    def test_cannot_reuse_selection_for_other_cr_or_changed_row(self):
        ref = self.list_ref()
        changed = [dict(ROWS[0], fileName="changed.PDF")]
        with patch.object(app, "get_nims", side_effect=AssertionError("No PDF fetch")):
            with patch.object(app, "load_catalogue", return_value=(ROWS, True)):
                self.assertEqual(self.open_ref(ref, OTHER_CR).status_code, 404)
            with patch.object(app, "load_catalogue", return_value=(changed, True)):
                self.assertEqual(self.open_ref(ref).status_code, 404)
            with patch.object(app.time, "time", return_value=time.time()+901):
                self.assertEqual(self.open_ref(ref).status_code, 410)

    def test_rejects_wrong_patient_pdf_and_reports_login_requirement(self):
        ref = self.list_ref()
        with patch.object(app, "load_catalogue", return_value=(ROWS, True)):
            with patch.object(app, "get_nims", return_value=pdf_with_cr(OTHER_CR)):
                r = self.open_ref(ref)
                self.assertEqual(r.status_code, 422)
                self.assertNotIn(OTHER_CR, r.text)
            with patch.object(app, "get_nims", side_effect=PermissionError):
                self.assertEqual(self.open_ref(ref).status_code, 403)

    def test_access_checks_remain_in_place(self):
        with patch.object(app, "load_catalogue", side_effect=AssertionError("No NIMS call")):
            self.assertEqual(self.client.post("/reports", data={"cr": CR}).status_code, 401)
            with patch.dict(os.environ, {"NIMS_PATIENT_ACCESS_ENABLED": "false"}):
                self.assertEqual(self.client.post("/reports", data={"cr": CR}, auth=self.auth).status_code, 503)
                self.assertEqual(self.open_ref("invalid").status_code, 503)


if __name__ == "__main__":
    unittest.main()
