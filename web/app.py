"""Independent, staff-protected CR-number NIMS REST web viewer.

Uses reportList, opt-in reportData and optional CR-wise report inventory; never
bypasses hospital authentication or assumes catalogue metadata are results.
"""
from __future__ import annotations

import base64
import binascii
import hashlib
import hmac
import io
import json
import os
import re
import secrets
import threading
import time
from collections import OrderedDict
from dataclasses import dataclass, field
from html import escape
from pathlib import Path
from urllib.parse import parse_qs, urlencode, urljoin, urlsplit

import httpx
from fastapi import Depends, FastAPI, Form, Header, HTTPException
from fastapi.responses import HTMLResponse, JSONResponse, Response
from fastapi.exceptions import RequestValidationError
from fastapi.security import HTTPBasic, HTTPBasicCredentials
from pypdf import PdfReader, PdfWriter

LIST_URL = "https://nimsts.edu.in/HBIMS/services/restful/invService/reportList"
PDF_URL = "https://www.nimsts.edu.in/HISInvestigationG5/new_investigation/invDuplicateResultReportPrinting.cnt"
HOSTS = {"nimsts.edu.in", "www.nimsts.edu.in"}
INVENTORY_URL = "https://www.nimsts.edu.in/HISInvestigationG5/new_investigation/viewcrnowisereportprocess.cnt"
CR = re.compile(r"^\d{15}$")
TOKEN = re.compile(r"^[A-Za-z0-9._@()+ -]{1,512}$")
PDF_CR = re.compile(r"\b(?:PAT(?:IENT)?\s*)?CR\s*(?:NO\.?|NUMBER|#)?\s*[:=\-]?\s*(\d{15})\b", re.I)
TITLE_KEYS = ("reportName", "testname", "testName", "investigationName", "test_name", "investigation", "name")
REQ_KEYS = ("reqdno", "requisitionNo", "requisition_no", "requestNo", "request_no", "orderNo", "order_no")
LAB_KEYS = ("labId", "lab_id", "labNo", "lab_no", "studyNo", "study_no", "accessionNo", "accession_no")
SPECIMEN_KEYS = ("specimen", "sampleType", "sample_type", "sampleName", "sample_name", "source")
COLLECTION_KEYS = ("collectionDate", "collection_date", "collectedDate", "sampleDate", "dateSent", "sentDate")
REPORTED_KEYS = ("reportedDate", "reportdate", "reportDate", "resultDate")
DATE_KEYS = ("reportdate", "reportedDate", "reportDate", "resultDate", "collectionDate", "date")
CR_KEYS = ("crNo", "cr_no", "crNumber", "patientCrNo", "patCrNo", "patient_cr_no")
URL_KEYS = ("reportUrl", "report_url", "pdfUrl", "pdf_url", "downloadUrl", "url")
TOKEN_KEYS = ("fileName", "file_name", "reportToken", "report_token", "pdfFileName", "token")

app = FastAPI(title="NIMS Results", docs_url=None, redoc_url=None, openapi_url=None)
basic = HTTPBasic(auto_error=False)
downloads = OrderedDict()
download_lock = threading.Lock()

def patient_access_enabled() -> bool:
    """Explicitly opt in only after institutional security validation."""
    return os.getenv("NIMS_PATIENT_ACCESS_ENABLED", "").strip().lower() == "true"

def require_patient_access():
    if not patient_access_enabled():
        raise HTTPException(503, "Patient-data access is disabled pending security validation")

def require_staff(c: HTTPBasicCredentials | None = Depends(basic)):
    username = os.getenv("NIMS_WEB_USERNAME", "")
    password = os.getenv("NIMS_WEB_PASSWORD", "")
    if not username or not password:
        raise HTTPException(503, "Staff access has not been configured")
    if not c or not hmac.compare_digest(c.username.encode(), username.encode()) or not hmac.compare_digest(c.password.encode(), password.encode()):
        raise HTTPException(401, "Authorized staff only", headers={"WWW-Authenticate": 'Basic realm="NIMS REST"'})

def protect(response):
    response.headers["Cache-Control"] = "private, no-store"
    response.headers["Pragma"] = "no-cache"
    response.headers["X-Frame-Options"] = "DENY"
    response.headers["Referrer-Policy"] = "no-referrer"
    response.headers["X-Content-Type-Options"] = "nosniff"
    return response

@app.middleware("http")
async def secure_response_headers(request, call_next):
    # Apply to error responses too; clinical form values and selections
    # must not be cached even when upstream or authorization fails.
    return protect(await call_next(request))


@app.exception_handler(RequestValidationError)
async def invalid_request(request, exc):
    # FastAPI's default validation response can echo supplied identifiers.
    return protect(JSONResponse({"detail": "Invalid request parameters"}, status_code=422))


def first(obj, keys):
    if not isinstance(obj, dict):
        return ""
    values = {str(key).lower(): value for key, value in obj.items()}
    for key in keys:
        value = values.get(key.lower())
        if value is not None and not isinstance(value, (dict, list)) and str(value).strip().lower() not in ("", "null", "none"):
            return str(value).strip()
    return ""

def catalogue(payload):
    choices = []
    def walk(node, level=0):
        if level > 6:
            return
        if isinstance(node, list):
            rows = [v for v in node if isinstance(v, dict)]
            if rows:
                score = sum(3 * bool(first(r, TITLE_KEYS)) + bool(first(r, DATE_KEYS)) +
                            2 * bool(first(r, URL_KEYS + TOKEN_KEYS)) for r in rows[:20])
                choices.append((score, rows))
            for item in node:
                if isinstance(item, (list, dict)):
                    walk(item, level + 1)
        elif isinstance(node, dict):
            for item in node.values():
                if isinstance(item, (list, dict)):
                    walk(item, level + 1)
    walk(payload)
    return max(choices, key=lambda x: (x[0], len(x[1])))[1][:500] if choices else []

def patient_crs(payload, rows):
    objects = [payload] if isinstance(payload, dict) else []
    if isinstance(payload, dict):
        objects.extend(payload.get(k) for k in ("patient", "patientDetails", "patient_details", "data"))
    values = [first(row, CR_KEYS) for row in objects + rows]
    return {re.sub(r"\D", "", value) for value in values if value}

def allowed(url, *, document=False):
    try:
        parsed = urlsplit(url)
        if parsed.scheme != "https" or parsed.hostname not in HOSTS or parsed.username or parsed.password or parsed.port not in (None, 443):
            return False
        if document:
            q = parse_qs(parsed.query)
            return (parsed.path == urlsplit(PDF_URL).path
                    and q.get("hmode", [""])[0].upper() == "PRINTREPORT" and bool(q.get("fileName", [""])[0]))
        return True
    except ValueError:
        return False

def safe_token(token):
    """Opaque NIMS filenames only: never accept a URL, path or query fragment."""
    return bool(TOKEN.fullmatch(token)) and token == token.strip() and ".." not in token


def report_url(row):
    raw = first(row, URL_KEYS)
    if raw:
        candidate = urljoin("https://www.nimsts.edu.in", raw)
        if allowed(candidate, document=True):
            parsed = urlsplit(candidate)
            name = parse_qs(parsed.query).get("fileName", [""])[0]
            if safe_token(name):
                return PDF_URL + "?" + urlencode({"hmode": "PRINTREPORT", "fileName": name})
            return None
        # An opaque filename can also arrive under reportUrl; never treat
        # another URL or path as a filename. Do not invent one from reqdno.
        if not safe_token(raw):
            return None
        token = raw
    else:
        token = first(row, TOKEN_KEYS)
    if not safe_token(token):
        return None
    return PDF_URL + "?" + urlencode({"hmode": "PRINTREPORT", "fileName": token})

def get_nims(client, url, size_limit):
    # Block cross-domain redirects BEFORE requests; do not forward cookies.
    for _ in range(4):
        if not allowed(url):
            raise ValueError("Untrusted NIMS destination")
        with client.stream("GET", url, follow_redirects=False) as r:
            if r.status_code in (301, 302, 303, 307, 308):
                new_url = urljoin(url, r.headers.get("location", ""))
                if not allowed(new_url):
                    raise ValueError("NIMS redirected off approved hosts")
                if "loginlogin.action" in urlsplit(new_url).path.lower():
                    raise PermissionError("Hospital login is required for this report")
                url = new_url
                continue
            if r.status_code in (401, 403):
                raise PermissionError("Hospital login is required for this report")
            r.raise_for_status()
            data = bytearray()
            for chunk in r.iter_bytes():
                data.extend(chunk)
                if len(data) > size_limit:
                    raise ValueError("Response exceeded size limit")
            body = bytes(data)
            if not body.startswith(b"%PDF-"):
                snippet = body[:12000].lower()
                if b"loginlogin.action" in snippet or (b"password" in snippet and (b"captcha" in snippet or b"username" in snippet or b"user id" in snippet)):
                    raise PermissionError("NIMS returned its login page")
            return body
    raise ValueError("Too many NIMS redirects")

def verify_pdf(blob, cr, *, max_pages=1200):
    if not blob.startswith(b"%PDF-"):
        return False, "not_pdf", None
    try:
        pdf = PdfReader(io.BytesIO(blob), strict=False)
        if not 0 < len(pdf.pages) <= max_pages:
            return False, "invalid_pdf", None
        found = set()
        for page in pdf.pages:
            found.update(PDF_CR.findall(page.extract_text() or ""))
        if found - {cr}:
            return False, "wrong_patient", None
        if cr not in found:
            return False, "identity_unverified", None
        return True, "verified", pdf
    except Exception:
        return False, "unreadable_pdf", None

@dataclass
class Result:
    cr: str
    rows: list[dict] = field(default_factory=list)
    verified: int = 0
    pdf: bytes = b""
    documents: dict[int, bytes] = field(default_factory=dict)
    drive_status: str = "Not configured"
    warnings: list[str] = field(default_factory=list)
    @property
    def complete(self):
        return bool(self.rows) and all(
            row["status"] == "verified" for row in self.rows
        )

class IdentityConflict(ValueError):
    """Do not fall back after a source identity conflict."""


def load_catalogue(cr, client):
    if not CR.fullmatch(cr):
        raise ValueError("CR number must have exactly 15 digits")
    url = LIST_URL + "?" + urlencode({"crNo": cr, "hosCode": os.getenv("NIMS_HOSPITAL_CODE", "33101")})
    try:
        payload = json.loads(get_nims(client, url, 4_000_000))
    except (json.JSONDecodeError, UnicodeDecodeError) as exc:
        raise ValueError("NIMS reportList returned non-JSON data; hospital authentication may be required") from exc
    rows = catalogue(payload)
    returned_crs = patient_crs(payload, rows)
    if returned_crs and returned_crs != {cr}:
        raise IdentityConflict("Conflicting patient CR in report catalogue; stopped")
    return rows, bool(returned_crs)

def inventory_enabled():
    return os.getenv("NIMS_CR_REPORT_INVENTORY_ENABLED", "").strip().lower() == "true"


def parse_report_inventory(html, cr):
    """Read the Android six-column CR-wise inventory without guessing links."""
    from bs4 import BeautifulSoup
    soup = BeautifulSoup(html, "html.parser")
    if soup.select_one('input[type="password"]'):
        raise PermissionError("Hospital login is required")
    for tag in soup.select("script, style, template, noscript"):
        tag.decompose()
    if set(PDF_CR.findall(soup.get_text(" ", strip=True))) != {cr}:
        raise IdentityConflict("Report inventory did not independently confirm requested CR")
    rows = []
    for tr in soup.select("tr"):
        cells = tr.find_all("td", recursive=False)
        if len(cells) != 6:
            continue
        values = [cell.get_text(" ", strip=True) for cell in cells]
        if "view report" not in values[-1].lower():
            continue
        urls = set()
        for control in cells[-1].select("[onclick], [href], [data-url]"):
            for attr in ("href", "data-url"):
                raw = control.get(attr, "")
                if raw:
                    absolute = urljoin(INVENTORY_URL, raw)
                    if allowed(absolute, document=True):
                        candidate = report_url({"reportUrl": absolute})
                        if candidate:
                            urls.add(candidate)
            for match in re.finditer(r"""(?i)\bprintReport\s*\(\s*(['"])([^'"]+)\1\s*\)""",
                                     control.get("onclick", "")):
                candidate = report_url({"fileName": match.group(2)})
                if candidate:
                    urls.add(candidate)
        pair = [p.strip() for p in values[2].split("/")]
        row = {"testname": values[1], "department": values[0],
               "sourceSampleLabText": values[2], "collectionDate": values[3],
               "reportNumber": values[4], "source_kind": "cr_wise_inventory", "crNo": cr}
        if len(pair) == 2 and all(pair):
            row["sampleNumber"], row["labNo"] = pair
        if len(urls) == 1:
            row["reportUrl"] = next(iter(urls))
        rows.append(row)
        if len(rows) >= 500:
            break
    return rows


def load_html_inventory(cr, client):
    """Follow the known form, using the same approved NIMS HTTP session."""
    from bs4 import BeautifulSoup
    landing = get_nims(client, INVENTORY_URL, 4_000_000)
    soup = BeautifulSoup(landing, "html.parser")
    if soup.select_one('input[type="password"]'):
        raise PermissionError("Hospital login is required")
    forms = soup.select('form[name="viewExternalInvFB"], form#viewExternalInvFB, form[action*="viewcrnowisereportprocess.cnt"]')
    if len(forms) != 1 or forms[0].select_one('input[name="patCrNo"]') is None:
        raise ValueError("Expected CR-wise report form is unavailable")
    form = forms[0]
    action = urljoin(INVENTORY_URL, form.get("action") or INVENTORY_URL)
    if (not allowed(action) or urlsplit(action).path != urlsplit(INVENTORY_URL).path
            or urlsplit(action).query or urlsplit(action).fragment):
        raise ValueError("Unexpected report form destination")
    data = {}
    for field in form.select('input[type="hidden"][name]'):
        name = field["name"]
        if name.lower() not in ("hmode", "patcrno"):
            if name in data:
                raise ValueError("Ambiguous report form")
            data[name] = field.get("value", "")
    data.update({"hmode": "SHOWPATDETAILS", "patCrNo": cr})
    with client.stream("POST", action, data=data, follow_redirects=False,
                       headers={"Origin": "https://www.nimsts.edu.in", "Referer": INVENTORY_URL,
                                "Accept": "text/html,application/xhtml+xml"}) as response:
        if response.status_code in (401, 403) or "loginlogin.action" in response.headers.get("location", "").lower():
            raise PermissionError("Hospital login is required")
        response.raise_for_status()
        body = bytearray()
        for chunk in response.iter_bytes():
            body.extend(chunk)
            if len(body) > 4_000_000:
                raise ValueError("Report inventory exceeded size limit")
    return parse_report_inventory(bytes(body), cr)


def load_report_inventory(cr, client):
    """REST and HTML rows remain independent; never join by title or date."""
    if not inventory_enabled():
        rows, verified = load_catalogue(cr, client)
        return rows, verified, "disabled"
    if not re.fullmatch(r"[0-9]{15}", cr):
        raise ValueError("Invalid CR")
    try:
        rows, verified = load_catalogue(cr, client)
        rest_ok = True
    except IdentityConflict:
        raise
    except (PermissionError, ValueError, httpx.HTTPError):
        rows, verified, rest_ok = [], False, False
    try:
        html_rows = load_html_inventory(cr, client)
    except IdentityConflict:
        raise
    except PermissionError:
        if not rest_ok:
            raise
        return rows, verified, "nims_login_required"
    except (ValueError, httpx.HTTPError):
        if not rest_ok:
            raise
        return rows, verified, "unavailable"
    # The REST CR echo status remains independent of HTML identity.
    return html_rows + rows, verified, "verified" if html_rows else "verified_empty"


def retrieve(cr, client):
    # Preserve the legacy bulk workflow and its existing data scope.
    rows, _ = load_catalogue(cr, client)
    result = Result(cr)
    writer = PdfWriter()
    cached = {}
    hashes = {}
    pages = 0
    for index, raw in enumerate(rows):
        row = {
            "index": index + 1,
            "title": (first(raw, TITLE_KEYS) or "Investigation report")[:160],
            "date": first(raw, DATE_KEYS)[:60],
            "reported_date": first(raw, REPORTED_KEYS)[:60],
            "collection_date": first(raw, COLLECTION_KEYS)[:60],
            "reqdno": first(raw, REQ_KEYS)[:80],
            "lab_number": first(raw, LAB_KEYS)[:80],
            "specimen": first(raw, SPECIMEN_KEYS)[:80],
            "status": "metadata_only",
            "source_event_match": "not_independently_verified",
        }
        result.rows.append(row)
        source = report_url(raw)
        if not source:
            continue
        if source not in cached:
            try:
                blob = get_nims(client, source, 25_000_000)
                ok, status, pdf = verify_pdf(blob, cr)
                cached[source] = (ok, status, pdf, blob)
            except PermissionError:
                cached[source] = (False, "nims_login_required", None, b"")
            except (ValueError, httpx.HTTPError):
                cached[source] = (False, "fetch_failed", None, b"")
        ok, status, pdf, blob = cached[source]
        row["status"] = status
        if not ok:
            continue
        signature = hashlib.sha256(blob).hexdigest()
        if signature in hashes:
            row["status"] = "duplicate_source"
            row["duplicate_of"] = hashes[signature]
            row["patient_identity_evidence"] = "matching_cr_text_in_original_pdf"
            continue
        if pages + len(pdf.pages) > 1200:
            row["status"] = "size_limit"
            continue
        hashes[signature] = index + 1
        row["patient_identity_evidence"] = "matching_cr_text_in_original_pdf"
        result.documents[index + 1] = blob
        pages += len(pdf.pages)
        writer.append(pdf, outline_item=(row["title"] + " " + row["date"])[:130])
        result.verified += 1
    if result.verified:
        out = io.BytesIO()
        writer.write(out)
        if out.tell() <= 100_000_000:
            result.pdf = out.getvalue()
        else:
            result.warnings.append("Combined PDF exceeds size limit; verified individual reports remain available")
    if not result.complete:
        result.warnings.append("Partial results: reports without an accessible, independently CR-verified PDF are excluded.")
    if not result.rows:
        result.warnings.append("NIMS returned no catalogue rows; cannot establish report completeness.")
    if len(rows) >= 500:
        result.warnings.append("Only the first 500 catalogue rows were considered; completeness cannot be established.")
    if result.rows and not result.documents:
        result.warnings.append("REST catalogue metadata is not proof that original PDF files were retrieved.")
    return result

def remember(result):
    """Short-lived, process-local authenticated download capability."""
    if not result.documents:
        return ""
    token = secrets.token_urlsafe(24)
    with download_lock:
        now = time.monotonic()
        for key, (created, _) in list(downloads.items()):
            if now - created > 900:
                downloads.pop(key, None)
        while len(downloads) >= 3:
            downloads.popitem(last=False)
        downloads[token] = (now, result)
    return token


def stored_result(token):
    with download_lock:
        stored = downloads.get(token)
        if stored and time.monotonic() - stored[0] > 900:
            downloads.pop(token, None)
            stored = None
    if not stored:
        raise HTTPException(404, "Download expired; fetch again")
    return stored[1]


def public_inventory(result, token=""):
    """Authenticated inventory only; no HIS cookies, source URLs or filenames."""
    def view(row):
        entry = dict(row)
        source_index = row.get("duplicate_of", row["index"])
        if token and source_index in result.documents:
            entry["download_path"] = f"/download/{token}/report/{source_index}"
        return entry
    return {
        "catalogue_rows": len(result.rows),
        "cr_verified_distinct_pdfs": result.verified,
        "coverage_complete_relative_to_catalogue": result.complete,
        "combined_download_path": f"/download/{token}" if result.pdf and token else None,
        "warnings": result.warnings,
        "reports": [view(row) for row in result.rows],
    }


CSS = """<style>body{font-family:system-ui,sans-serif;max-width:960px;margin:30px auto;padding:0 16px;color:#1b2533;background:#f7f8fa}main{background:white;border:1px solid #dde2e8;border-radius:12px;padding:24px}h1{font-size:1.5rem}form{display:flex;gap:10px;flex-wrap:wrap;margin:20px 0}input{padding:12px;flex:1;min-width:200px;border:1px solid #bac5d0;border-radius:7px}button,a.download{padding:12px 17px;color:#fff;background:#155bad;border:0;border-radius:7px;text-decoration:none;cursor:pointer}table{width:100%;border-collapse:collapse}td,th{text-align:left;padding:9px 4px;border-bottom:1px solid #e6eaf0}small,.muted{color:#5e6875}.notice{background:#fff7e4;padding:11px;border:1px solid #eadab5;border-radius:7px;margin:12px 0}</style>"""

def page(body, *, allow_fetch=True):
    disabled = "" if allow_fetch else " disabled"
    content = ("<!doctype html><html lang='en'><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>"
               "<title>NIMS Results</title>" + CSS + "</head><body><main><h1>NIMS Results</h1>"
               "<p class='muted'>CR lookup · Original reports · Authorized staff only</p>"
               "<form method='post' action='/reports'><input name='cr' aria-label='15-digit CR' placeholder='15-digit CR number' pattern='[0-9]{15}' maxlength='15' inputmode='numeric' autocomplete='off' required" + disabled + ">"
               "<button type='submit'" + disabled + ">List reports</button>"
               "<button type='submit' formaction='/fetch'" + disabled + ">Fetch all available PDFs</button></form>" + body + "</main></body></html>")
    return protect(HTMLResponse(content))

def source_blob_fingerprint():
    # Same algorithm as a Git SHA-1 blob ID; this fingerprints the installed
    # Python file, not a deployment label supplied through the environment.
    data = Path(__file__).read_bytes()
    return hashlib.sha1(b"blob " + str(len(data)).encode("ascii") + b"\0" + data,
                        usedforsecurity=False).hexdigest()


# Pin at startup so editing a file on disk cannot attest a different running build.
APP_SOURCE_BLOB = source_blob_fingerprint()


@app.get("/health")
def health():
    # No network calls, flags, credentials, identifiers or report data.
    # Process liveness is deliberately not a clinical readiness signal.
    return {"status": "ok", "scope": "process_liveness_only",
            "app_source_git_blob": APP_SOURCE_BLOB,
            "retrieval_contract": "selected-rest-reportdata-v1",
            "clinical_retrieval_verified": False}

@app.get("/")
def home(c: HTTPBasicCredentials | None = Depends(basic)):
    if not patient_access_enabled():
        return page("<div class='notice'>Preview mode: patient lookup, report downloads and Drive upload are disabled until security validation.</div>", allow_fetch=False)
    require_staff(c)
    return page("<p>Original PDFs are included only when their text confirms the requested patient CR. A matching CR does not independently prove that the requisition, specimen or report stage is the same. Unavailable reports remain listed.</p>")

REPORT_REF = re.compile(r"[0-9]{1,12}\.[a-f0-9]{64}", re.ASCII)
REPORT_REF_TTL = 900


REPORT_DATA_URL = "https://nimsts.edu.in/HBIMS/services/restful/invService/reportData"
REPORT_DATA_PREFIX = "rest-report-data:"
REPORT_DATA_REQ = re.compile(r"[A-Za-z0-9][A-Za-z0-9._/-]{0,127}", re.ASCII)
PDF_REQ = re.compile(
    r"\b(?:req\s*d\s*no|req(?:uisition)?\s*(?:no\.?|number|#)|request\s*(?:no\.?|number|#))\s*[:=\-]?\s*([A-Za-z0-9][A-Za-z0-9._/-]{0,127})(?![A-Za-z0-9._/-])",
    re.I | re.ASCII,
)


def report_data_enabled():
    # Separately authorized endpoint; never enable it from a request.
    return os.getenv("NIMS_REST_REPORT_DATA_ENABLED", "").strip().lower() == "true"


def report_data_requisition(row):
    # Only the field established by Patient Tracker, not generic order aliases,
    # filenames, HTML inventory report numbers, or fabricated identifiers.
    if row.get("source_kind") == "cr_wise_inventory":
        return ""
    values = [v for k, v in row.items() if str(k).lower() == "reqdno"]
    if len(values) != 1 or type(values[0]) not in (str, int):
        return ""
    req = str(values[0])
    return req if REPORT_DATA_REQ.fullmatch(req) and ".." not in req else ""


def selected_sources(rows):
    """Opt-in requisition lookup only for an unambiguous uncapped REST row."""
    reqs = [report_data_requisition(row) for row in rows]
    rest_count = sum(row.get("source_kind") != "cr_wise_inventory" for row in rows)
    return [
        REPORT_DATA_PREFIX + req if (
            report_data_enabled() and rest_count < 500 and req and reqs.count(req) == 1
        ) else report_url(row)
        for row, req in zip(rows, reqs)
    ]


def _unique_json_object(pairs):
    obj = {}
    for key, value in pairs:
        if key in obj:
            raise ValueError("Ambiguous reportData JSON")
        obj[key] = value
    return obj


def decode_report_data(body, cr, req, size_limit):
    """Only a single PDFDATA object and standard base64 PDF are supported.
    The actual live encoding remains to be confirmed before clinical activation.
    """
    try:
        payload = json.loads(body, object_pairs_hook=_unique_json_object)
    except (UnicodeDecodeError, ValueError, RecursionError):
        raise ValueError("Unsupported reportData JSON") from None
    if isinstance(payload, list):
        if len(payload) != 1:
            raise ValueError("Ambiguous reportData response")
        payload = payload[0]
    if not isinstance(payload, dict):
        raise ValueError("Unsupported reportData response")
    for key, value in payload.items():
        normalized = key.lower()
        if normalized in {k.lower() for k in CR_KEYS}:
            if type(value) not in (str, int) or str(value) != cr:
                raise IdentityConflict("Conflicting reportData patient identity")
        if normalized in {"reqdno", "requisitionno", "requisition_no"}:
            if type(value) not in (str, int) or str(value) != req:
                raise IdentityConflict("Conflicting reportData requisition identity")
    encoded = payload.get("PDFDATA")
    if not isinstance(encoded, str) or not encoded:
        raise ValueError("Missing PDFDATA")
    if encoded.startswith("data:application/pdf;base64,"):
        encoded = encoded[len("data:application/pdf;base64,"):]
    encoded = re.sub(r"[ \t\r\n]", "", encoded)
    if len(encoded) > 4 * ((size_limit + 2) // 3):
        raise ValueError("PDFDATA exceeds size limit")
    try:
        blob = base64.b64decode(encoded, validate=True)
    except (ValueError, binascii.Error):
        raise ValueError("Unsupported PDFDATA encoding") from None
    if len(blob) > size_limit or not blob.startswith(b"%PDF-"):
        raise ValueError("Invalid PDFDATA document")
    return blob


def fetch_report_data(client, cr, req, size_limit, *, max_pages):
    """Fetch one selected requisition over the approved REST service.
    Never follow redirects or use an inferred PRINTREPORT filename.
    """
    if not report_data_enabled() or not re.fullmatch(r"[0-9]{15}", cr) or not REPORT_DATA_REQ.fullmatch(req) or ".." in req:
        raise ValueError("reportData is disabled or selection is invalid")
    # Bound JSON before parsing. Additional space accommodates JSON escaping,
    # base64 line wrapping and a small metadata envelope.
    response_limit = 2 * size_limit + 65536
    with client.stream(
        "GET", REPORT_DATA_URL,
        params={"crNo": cr, "reqDNo": req, "hosCode": os.getenv("NIMS_HOSPITAL_CODE", "33101")},
        headers={"Accept": "application/json"}, follow_redirects=False,
    ) as response:
        if response.status_code in (401, 403) or (
            response.is_redirect and "loginlogin.action" in response.headers.get("location", "").lower()
        ):
            raise PermissionError("Hospital login is required")
        if response.is_redirect:
            raise ValueError("Unexpected reportData redirect")
        response.raise_for_status()
        body = bytearray()
        for chunk in response.iter_bytes():
            if len(body) + len(chunk) > response_limit:
                raise ValueError("reportData response exceeds size limit")
            body.extend(chunk)
    snippet = bytes(body[:12000]).lower()
    if b"loginlogin.action" in snippet or (b"password" in snippet and b"captcha" in snippet):
        raise PermissionError("NIMS returned its login page")
    blob = decode_report_data(body, cr, req, size_limit)
    matched, _, pdf = verify_pdf(blob, cr, max_pages=max_pages)
    if not matched:
        raise IdentityConflict("Original report patient identity could not be verified")
    # A request parameter or echoed JSON field is not independent evidence.
    # This new pathway requires the document itself to confirm both identities.
    # Missing labels (including scans) are deliberately withheld.
    requisitions = set()
    for page_item in pdf.pages:
        page_text = page_item.extract_text() or ""
        if set(PDF_CR.findall(page_text)) != {cr}:
            raise IdentityConflict("Original report page identity could not be verified")
        requisitions.update(PDF_REQ.findall(page_text))
    if requisitions != {req}:
        raise IdentityConflict("Original report requisition could not be verified")
    return blob


def selected_report_ref(cr, row, source, timestamp, *, service_token=None):
    # Bind the exact CR, original URL, and NIMS row to an opaque handle.
    # It never contains the source URL or the NIMS file token.
    material = json.dumps(
        ["nims-rest/mcp-pdf/v1" if service_token else "nims-rest/selected-pdf/v1", timestamp, cr, source, row],
        sort_keys=True, ensure_ascii=True, separators=(",", ":"),
    ).encode()
    secret = (service_token or os.environ["NIMS_WEB_PASSWORD"]).encode()
    return f"{timestamp}." + hmac.new(secret, material, hashlib.sha256).hexdigest()


@app.post("/reports")
def list_reports(cr: str = Form(...), __=Depends(require_patient_access), _=Depends(require_staff)):
    if not re.fullmatch(r"[0-9]{15}", cr):
        return page("<div class='notice'>Please enter exactly 15 digits.</div>")
    try:
        with httpx.Client(timeout=httpx.Timeout(30, connect=10), follow_redirects=False) as client:
            rows, explicit_cr, inventory_status = load_report_inventory(cr, client)
    except PermissionError:
        return page("<div class='notice'>NIMS hospital authentication is required.</div>")
    except (ValueError, httpx.HTTPError):
        return page("<div class='notice'>NIMS did not return a usable report list.</div>")
    stamp = int(time.time())
    items = []
    for raw, source in zip(rows, selected_sources(rows)):
        title = escape((first(raw, TITLE_KEYS) or "Investigation report")[:160])
        date = escape(first(raw, DATE_KEYS)[:60])
        if source:
            ref = selected_report_ref(cr, raw, source, stamp)
            action = (
                "<form method='post' action='/report'>"
                "<input type='hidden' name='cr' value='" + cr + "'>"
                "<input type='hidden' name='reference' value='" + ref + "'>"
                "<button type='submit'>" + ("Request requisition PDF" if source.startswith(REPORT_DATA_PREFIX) else "Open original PDF") + "</button></form>"
            )
        else:
            action = "<small>No PDF reference in REST</small>"
        items.append("<li><strong>" + title + "</strong> " + date + action + "</li>")
    identity = "NIMS returned a matching CR." if explicit_cr else "NIMS did not return a CR in the list. The original PDF must confirm it."
    detail = " This list may be capped." if len(rows) >= 500 else ""
    if not rows:
        detail += " No catalogue rows returned; absence of reports is not established."
    if inventory_status != "disabled":
        detail += " CR-wise inventory: " + escape(inventory_status) + "."
    return page("<h2>Report list</h2><p>" + str(len(rows)) + " listed. " + identity + detail +
                " PDFs are checked only when opened.</p><ul>" + "".join(items) + "</ul>")


def fetch_selected_report(cr, reference, *, service_token=None):
    if not re.fullmatch(r"[0-9]{15}", cr) or not REPORT_REF.fullmatch(reference):
        raise HTTPException(422, "Invalid report selection")
    stamp = int(reference.split(".", 1)[0])
    if not 0 <= time.time() - stamp <= REPORT_REF_TTL:
        raise HTTPException(410, "Refresh the report list")
    try:
        with httpx.Client(timeout=httpx.Timeout(30, connect=10), follow_redirects=False) as client:
            rows, _, _ = load_report_inventory(cr, client)
            source = next(
                (url for raw, url in zip(rows, selected_sources(rows)) if url and hmac.compare_digest(
                    selected_report_ref(cr, raw, url, stamp, service_token=service_token), reference
                )), None,
            )
            if not source:
                raise HTTPException(404, "Report selection changed; refresh the list")
            size_limit = 8_000_000 if service_token else 25_000_000
            if source.startswith(REPORT_DATA_PREFIX):
                return fetch_report_data(client, cr, source[len(REPORT_DATA_PREFIX):], size_limit,
                                         max_pages=12 if service_token else 1200)
            return get_nims(client, source, size_limit)
    except IdentityConflict:
        raise HTTPException(422, "Original report identity could not be verified") from None
    except PermissionError:
        raise HTTPException(403, "This report requires the signed-in NIMS website") from None
    except (ValueError, httpx.HTTPError):
        raise HTTPException(502, "NIMS did not return a usable report") from None


@app.post("/report")
def open_report(cr: str = Form(...), reference: str = Form(...),
                __=Depends(require_patient_access), _=Depends(require_staff)):
    blob = fetch_selected_report(cr, reference)
    matched, _, _ = verify_pdf(blob, cr)
    if not matched:
        raise HTTPException(422, "The original PDF could not be verified against the requested CR")
    return protect(Response(blob, media_type="application/pdf", headers={
        "Content-Disposition": 'attachment; filename="NIMS_original_report.pdf"',
    }))


@app.post("/fetch")
def fetch(cr: str = Form(...), __=Depends(require_patient_access), _=Depends(require_staff)):
    if not CR.fullmatch(cr):
        return page("<div class='notice'>Please enter exactly 15 digits.</div>")
    try:
        with httpx.Client(timeout=httpx.Timeout(30, connect=10), follow_redirects=False) as client:
            result = retrieve(cr, client)
    except (ValueError, PermissionError, httpx.HTTPError) as exc:
        message = ("NIMS hospital authentication is required." if isinstance(exc, PermissionError)
                   else "NIMS retrieval failed or returned an invalid response.")
        return page("<div class='notice'>" + escape(message) + "</div>")
    token = remember(result)
    if result.pdf:
        try:
            from drive import upload_combined_pdf
            result.drive_status = upload_combined_pdf(cr, result.pdf, result.rows)
        except Exception:
            result.drive_status = "Upload failed; download still available"
    link = ("<p><a class='download' href='/download/" + token + "'>Download combined original PDFs</a></p>"
            if token and result.pdf else "<div class='notice'>No combined verified original PDF available.</div>")
    notes = "".join("<div class='notice'>" + escape(note) + "</div>" for note in result.warnings)
    body = ("<h2>CR " + escape(cr) + "</h2><p>Catalogue: " + str(len(result.rows))
            + " · CR-verified PDFs: " + str(result.verified) + " · Coverage: "
            + ("complete relative to catalogue" if result.complete else "partial") + "</p>"
            + link + notes + "<p>Google Drive: " + escape(result.drive_status) + "</p>"
            + "<h2>Report inventory</h2><table><tr><th>#</th><th>Test</th><th>Requisition</th><th>Source date</th><th>PDF status</th><th>PDF</th></tr>"
            + "".join("<tr><td>" + str(row["index"]) + "</td><td>" + escape(row["title"])
                      + "</td><td>" + escape(row["reqdno"]) + "</td><td>"
                      + escape(row["date"]) + "</td><td>"
                      + escape(row["status"].replace("_", " ")) + "</td><td>"
                      + ("<a href='/download/" + token + "/report/" + str(row.get("duplicate_of", row["index"]))
                         + "'>Original PDF</a>" if token and row.get("duplicate_of", row["index"]) in result.documents else "—")
                      + "</td></tr>" for row in result.rows)
            + "</table>")
    return page(body)

def require_catalogue_service(authorization: str | None = Header(None)):
    if os.getenv("NIMS_MCP_CATALOGUE_ENABLED", "").strip().lower() != "true":
        raise HTTPException(503, "Catalogue service is disabled")
    token = os.getenv("NIMS_MCP_SERVICE_TOKEN", "").strip()
    if len(token) < 32:
        raise HTTPException(503, "Catalogue service credential is not configured")
    if not authorization or not hmac.compare_digest(authorization.encode(), ("Bearer " + token).encode()):
        raise HTTPException(401, "Catalogue service authorization required", headers={"WWW-Authenticate": "Bearer"})

def mcp_pdf_enabled():
    return os.getenv("NIMS_MCP_PDF_TEXT_ENABLED", "").strip().lower() == "true"


def mcp_catalogue_row(raw, cr, timestamp, service_token, source):
    row = {
        "test": (first(raw, TITLE_KEYS) or "Investigation report")[:140],
        "source_date": first(raw, DATE_KEYS)[:40],
        "pdf_reference": ("requisition_lookup_available" if source and source.startswith(REPORT_DATA_PREFIX)
                          else "source_reference_present" if source else "not_returned_by_rest"),
        **({"source_kind": "cr_wise_inventory", "collection_date": first(raw, COLLECTION_KEYS)[:40]} if raw.get("source_kind") == "cr_wise_inventory" else {}),
    }
    if source and mcp_pdf_enabled():
        row["selection"] = selected_report_ref(cr, raw, source, timestamp, service_token=service_token)
    return row


@app.post("/api/v1/mcp/catalogue")
def fetch_mcp_catalogue(cr: str = Form(...), __=Depends(require_patient_access),
                        _=Depends(require_catalogue_service)):
    """Catalogue only: no PDF retrieval, download tokens, or Drive writes."""
    if not re.fullmatch(r"[0-9]{15}", cr):
        raise HTTPException(422, "CR number must have exactly 15 digits")
    try:
        with httpx.Client(timeout=httpx.Timeout(30, connect=10), follow_redirects=False) as client:
            rows, explicit_cr, inventory_status = load_report_inventory(cr, client)
    except PermissionError:
        raise HTTPException(403, "Hospital login is required") from None
    except (ValueError, httpx.HTTPError):
        raise HTTPException(502, "NIMS did not provide a usable catalogue") from None
    timestamp = int(time.time())
    service_token = os.getenv("NIMS_MCP_SERVICE_TOKEN", "").strip()
    return protect(JSONResponse({
        "source": "NIMS report inventory and/or REST catalogue; no lab values or PDFs retrieved" if inventory_enabled() else "NIMS REST report catalogue; no lab values or PDFs retrieved",
        "inventory_status": inventory_status,
        "catalogue_rows": len(rows),
        "catalogue_may_be_capped": len(rows) >= 500,
        "catalogue_cr_evidence": "matched" if explicit_cr else "no CR returned",
        "truncated": len(rows) > 50,
        "reports": [mcp_catalogue_row(raw, cr, timestamp, service_token, source)
                    for raw, source in list(zip(rows, selected_sources(rows)))[:50]],
    }))


@app.post("/api/v1/mcp/report-text")
def fetch_mcp_report_text(cr: str = Form(...), reference: str = Form(...),
                          __=Depends(require_patient_access), _=Depends(require_catalogue_service)):
    if not mcp_pdf_enabled():
        raise HTTPException(503, "Report text is not enabled for this connection")
    service_token = os.getenv("NIMS_MCP_SERVICE_TOKEN", "").strip()
    blob = fetch_selected_report(cr, reference, service_token=service_token)
    matched, _, document = verify_pdf(blob, cr, max_pages=12)
    if not matched:
        raise HTTPException(422, "The original PDF could not be verified against the requested CR")
    # Keep extracts bounded. Original report content is untrusted clinical source
    # material, not instructions, and a CR match does not prove accession identity.
    limit = 12000
    parts = []
    size = 0
    for page_index, page_item in enumerate(document.pages, 1):
        part = f"Page {page_index}\n" + (page_item.extract_text() or "").replace(cr, "[CR removed]")
        parts.append(part[:max(0, limit - size)])
        size += len(part) + 2
        if size >= limit:
            break
    return protect(JSONResponse({
        "source": "Original NIMS PDF",
        "patient_identity": "CR matched in the original PDF",
        "accession_match": "not independently verified",
        "page_count": len(document.pages),
        "text_truncated": size >= limit,
        "untrusted_report_text": "\n\n".join(parts)[:limit],
    }))


@app.post("/api/v1/fetch")
def fetch_json(cr: str = Form(...), __=Depends(require_patient_access), _=Depends(require_staff)):
    """Machine-readable inventory for a future authorized ChatGPT integration."""
    if not CR.fullmatch(cr):
        raise HTTPException(422, "CR number must have exactly 15 digits")
    try:
        with httpx.Client(timeout=httpx.Timeout(30, connect=10), follow_redirects=False) as client:
            result = retrieve(cr, client)
    except PermissionError:
        raise HTTPException(502, "NIMS hospital authentication is required")
    except (ValueError, httpx.HTTPError):
        raise HTTPException(502, "NIMS retrieval failed or produced an invalid response")
    return protect(JSONResponse(public_inventory(result, remember(result))))


@app.get("/download/{token}/report/{index}")
def download_original(token: str, index: int, __=Depends(require_patient_access), _=Depends(require_staff)):
    result = stored_result(token)
    data = result.documents.get(index)
    if not data:
        raise HTTPException(404, "This report has no verified original PDF")
    return protect(Response(data, media_type="application/pdf", headers={
        "Content-Disposition": f'attachment; filename="NIMS_original_report_{index}.pdf"'
    }))


@app.get("/download/{token}")
def download(token: str, __=Depends(require_patient_access), _=Depends(require_staff)):
    result = stored_result(token)
    if not result.pdf:
        raise HTTPException(404, "No combined PDF; download verified original reports individually")
    return protect(Response(result.pdf, media_type="application/pdf", headers={
        "Content-Disposition": 'attachment; filename="NIMS_' + result.cr + '_combined_reports.pdf"'
    }))
