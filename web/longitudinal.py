"""NIMS longitudinal results: private, fail-closed integration foundation.

The approved upstream is an explicit normalized contract, NOT the existing
reportList endpoint. Synthetic mode never contacts NIMS.
"""
import hashlib
import hmac
import json
import os
import re
import sqlite3
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import urlsplit

import httpx
from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import HTMLResponse, JSONResponse
from pydantic import BaseModel, ConfigDict, Field, ValidationError
from source_mapping import normalize_custom_sheet, normalize_report_catalogue

app = FastAPI(title="NIMS Results", docs_url=None, redoc_url=None, openapi_url=None)
CR_PATTERN = re.compile(r"[0-9]{15}")
DEMO_CR = "000000000000000"


class Lookup(BaseModel):
    model_config = ConfigDict(extra="forbid")
    cr: str = Field(pattern=r"^[0-9]{15}$")


class Observation(BaseModel):
    model_config = ConfigDict(extra="forbid")
    parameter: str = Field(min_length=1, max_length=200)
    value: str = Field(min_length=1, max_length=4000)
    unit: str = Field(default="", max_length=80)
    reference_range: str = Field(default="", max_length=200)


class Report(BaseModel):
    model_config = ConfigDict(extra="forbid")
    source_id: str = Field(min_length=1, max_length=200)
    revision: int = Field(ge=1)
    title: str = Field(min_length=1, max_length=200)
    lab_number: str = Field(default="", max_length=100)
    specimen: str = Field(default="", max_length=200)
    collected_at: datetime | None = None
    reported_at: datetime
    status: str = Field(pattern=r"^(preliminary|final|amended|cancelled)$")
    observations: list[Observation] = Field(default_factory=list, max_length=500)
    narrative: str = Field(default="", max_length=30000)


class Bundle(BaseModel):
    model_config = ConfigDict(extra="forbid")
    cr: str = Field(pattern=r"^[0-9]{15}$")
    complete: bool
    reports: list[Report] = Field(max_length=2000)
    custom_sheet_capture: dict | None = None
    report_list_capture: list[dict] | None = Field(default=None, max_length=10000)


def now():
    return datetime.now(timezone.utc).isoformat()


def mode():
    return os.getenv("NIMS_RESULTS_MODE", "disabled")


def authorize(request: Request, cr: str):
    if not CR_PATTERN.fullmatch(cr):
        raise HTTPException(422, "Invalid CR")
    if mode() == "demo" and cr == DEMO_CR:
        return
    if mode() != "approved":
        raise HTTPException(503, "Live access disabled")
    expected = os.getenv("NIMS_RESULTS_ACCESS_TOKEN", "")
    if len(expected) < 32:
        raise HTTPException(503, "Authorization not configured")
    presented = request.headers.get("authorization", "")
    if not hmac.compare_digest(presented.encode(), ("Bearer " + expected).encode()):
        raise HTTPException(401, "Unauthorized")
    allowed = set(os.getenv("NIMS_RESULTS_ALLOWED_CRS", "").split(","))
    if cr not in allowed:
        raise HTTPException(403, "CR not authorized")
    # If called from a browser, require the configured same-origin gateway.
    origin = request.headers.get("origin")
    if origin and origin != os.getenv("NIMS_RESULTS_DASHBOARD_ORIGIN"):
        raise HTTPException(403, "Origin not authorized")


def connect():
    default = "nims-demo.sqlite3" if mode() == "demo" else ""
    path = os.getenv("NIMS_RESULTS_DB", default)
    if not path:
        raise HTTPException(503, "Approved database not configured")
    # Deploy on a private encrypted volume. Do not use a shared public directory.
    target = Path(path)
    if not target.exists():
        try:
            fd = os.open(target, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
            os.close(fd)
        except FileExistsError:
            pass
    db = sqlite3.connect(path, timeout=15)
    db.execute("PRAGMA foreign_keys=ON")
    db.execute("PRAGMA busy_timeout=15000")
    db.executescript("""
    CREATE TABLE IF NOT EXISTS revisions(
      cr TEXT NOT NULL, source_id TEXT NOT NULL, revision INTEGER NOT NULL,
      content TEXT NOT NULL, digest TEXT NOT NULL, reported_at TEXT NOT NULL,
      PRIMARY KEY(cr,source_id,revision));
    CREATE TABLE IF NOT EXISTS syncs(
      id INTEGER PRIMARY KEY, cr TEXT NOT NULL, synced_at TEXT NOT NULL,
      complete INTEGER NOT NULL, received INTEGER NOT NULL, added INTEGER NOT NULL);
    CREATE TABLE IF NOT EXISTS source_captures(
      sync_id INTEGER PRIMARY KEY REFERENCES syncs(id), mapped TEXT NOT NULL);
    """)
    return db


def fetch_bundle(cr):
    if mode() == "demo":
        return Bundle(cr=cr, complete=True, reports=[
            Report(source_id="synthetic-creatinine-1", revision=1,
                   title="Serum creatinine", lab_number="DEMO",
                   specimen="Serum", reported_at=datetime(2026, 1, 1, tzinfo=timezone.utc),
                   status="final", observations=[Observation(parameter="Creatinine", value="1.1", unit="mg/dL")]),
            Report(source_id="synthetic-culture-1", revision=1,
                   title="Blood culture (synthetic)", specimen="Blood",
                   reported_at=datetime(2026, 1, 2, tzinfo=timezone.utc),
                   status="final", narrative="Synthetic report; not a clinical result.")
        ])
    endpoint = os.getenv("NIMS_APPROVED_EXPORT_URL", "")
    token = os.getenv("NIMS_APPROVED_EXPORT_TOKEN", "")
    try:
        u = urlsplit(endpoint)
        valid = (u.scheme == "https" and u.hostname and not u.username and not u.password
                 and not u.query and not u.fragment
                 and u.hostname == os.getenv("NIMS_APPROVED_EXPORT_HOST"))
    except ValueError:
        valid = False
    if not valid or not token:
        raise HTTPException(503, "Approved structured export not configured")
    try:
        with httpx.Client(timeout=httpx.Timeout(30, connect=10), follow_redirects=False, trust_env=False) as client:
            with client.stream("POST", endpoint, json={"cr": cr},
                               headers={"Authorization": "Bearer " + token, "Accept": "application/json"}) as response:
                response.raise_for_status()
                data = bytearray()
                for chunk in response.iter_bytes():
                    data.extend(chunk)
                    if len(data) > 20_000_000:
                        raise ValueError("Oversized export")
        bundle = Bundle.model_validate_json(data)
    except (httpx.HTTPError, ValidationError, ValueError):
        raise HTTPException(502, "Approved source unavailable or invalid; previous results retained") from None
    return bundle


def sync(cr, bundle):
    if bundle.cr != cr:
        raise HTTPException(502, "Source patient identity mismatch")
    # Captures are separate source evidence, never transformed into invented
    # report IDs, revisions or collection/report dates.
    captures = {}
    try:
        if bundle.custom_sheet_capture is not None:
            captures["custom_sheet"] = normalize_custom_sheet(bundle.custom_sheet_capture, cr)
        if bundle.report_list_capture is not None:
            captures["report_catalogue"] = normalize_report_catalogue(bundle.report_list_capture, cr)
    except ValueError:
        raise HTTPException(502, "Source capture invalid or identity unverified; refresh rolled back") from None
    seen = set()
    for report in bundle.reports:
        key = (report.source_id, report.revision)
        if key in seen or report.reported_at.utcoffset() is None or (
            report.collected_at is not None and report.collected_at.utcoffset() is None
        ):
            raise HTTPException(502, "Duplicate revision or missing source timezone")
        seen.add(key)
    db = connect()
    added = 0
    try:
        with db:
            db.execute("BEGIN IMMEDIATE")
            for report in bundle.reports:
                content = json.dumps(report.model_dump(mode="json"), sort_keys=True, ensure_ascii=False)
                digest = hashlib.sha256(content.encode()).hexdigest()
                old = db.execute("SELECT digest FROM revisions WHERE cr=? AND source_id=? AND revision=?",
                                 (cr, report.source_id, report.revision)).fetchone()
                if old:
                    if old[0] != digest:
                        raise HTTPException(502, "Source revision conflict; refresh rolled back")
                    continue
                db.execute("INSERT INTO revisions VALUES(?,?,?,?,?,?)",
                           (cr, report.source_id, report.revision, content, digest,
                            report.reported_at.astimezone(timezone.utc).isoformat()))
                added += 1
            receipt = db.execute("INSERT INTO syncs(cr,synced_at,complete,received,added) VALUES(?,?,?,?,?)",
                       (cr, now(), int(bundle.complete), len(bundle.reports), added))
            if captures:
                db.execute("INSERT INTO source_captures(sync_id,mapped) VALUES(?,?)",
                           (receipt.lastrowid, json.dumps(captures, ensure_ascii=False)))
    finally:
        db.close()
    return added


def snapshot(cr):
    db = connect()
    try:
        rows = db.execute("""
            SELECT r.content FROM revisions r WHERE r.cr=? AND r.revision=(
            SELECT MAX(x.revision) FROM revisions x WHERE x.cr=r.cr AND x.source_id=r.source_id)
            ORDER BY r.reported_at DESC,r.source_id""", (cr,)).fetchall()
        last = db.execute("SELECT synced_at,complete,received,added,id FROM syncs WHERE cr=? ORDER BY id DESC LIMIT 1",
                          (cr,)).fetchone()
        count = db.execute("SELECT COUNT(*) FROM revisions WHERE cr=?", (cr,)).fetchone()[0]
        capture = db.execute("SELECT mapped FROM source_captures WHERE sync_id=?", (last[4],)).fetchone() if last else None
    finally:
        db.close()
    return {"mode": mode(), "cr": cr, "last_successful_sync": last[0] if last else None,
            "latest_source_complete": bool(last[1]) if last else None,
            "latest_received": last[2] if last else 0, "latest_added": last[3] if last else 0,
            "retained_revisions": count, "reports": [json.loads(r[0]) for r in rows],
            "latest_source_captures": json.loads(capture[0]) if capture else {},
            "warning": "Source coverage is not independently verified; omitted reports are retained."}


@app.middleware("http")
async def private_headers(request, call_next):
    response = await call_next(request)
    response.headers["Cache-Control"] = "private, no-store"
    response.headers["Referrer-Policy"] = "no-referrer"
    response.headers["X-Content-Type-Options"] = "nosniff"
    response.headers["X-Frame-Options"] = "DENY"
    return response


@app.get("/health")
def health():
    return {"status": "ok", "mode": mode(), "live_source_validation": "not established by this health check"}


@app.post("/api/results/refresh")
def refresh(body: Lookup, request: Request):
    authorize(request, body.cr)
    sync(body.cr, fetch_bundle(body.cr))
    return snapshot(body.cr)


@app.post("/api/results/read")
def read(body: Lookup, request: Request):
    authorize(request, body.cr)
    return snapshot(body.cr)


@app.get("/", response_class=HTMLResponse)
def dashboard():
    return """<!doctype html><html><head><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1">
    <title>NIMS Results</title><style>body{font:16px system-ui;max-width:900px;margin:auto;padding:20px;background:#f6f8fa;color:#17283a}button,input{font:inherit;padding:10px;margin:5px}article{background:white;padding:14px;margin:12px 0;border:1px solid #ccd5df;border-radius:8px}pre{white-space:pre-wrap;overflow-wrap:anywhere}small{color:#526579}</style></head>
    <body><h1>NIMS Results</h1><p>Private longitudinal results. Synthetic demo CR: 000000000000000 (demo mode only).</p>
    <form id=f><label>CR number <input id=cr pattern="[0-9]{15}" maxlength=15 required autocomplete=off inputmode=numeric></label>
    <button type=submit>Refresh from source</button><button type=button id=read>Stored results</button></form>
    <p id=status role=status></p><main id=results></main>
    <script>
    const status=document.getElementById('status'), results=document.getElementById('results'), f=document.getElementById('f');
    function line(parent,tag,value){const el=document.createElement(tag);el.textContent=value;parent.append(el);}
    async function load(action){if(!f.reportValidity())return;results.replaceChildren();status.textContent='Retrieving…';
    try{const r=await fetch('/api/results/'+action,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({cr:document.getElementById('cr').value})});
    const d=await r.json();if(!r.ok)throw Error(typeof d.detail==='string'?d.detail:'Request failed');
    status.textContent=(d.mode==='demo'?'SYNTHETIC DEMO | ':'')+'Last successful sync: '+(d.last_successful_sync||'Never')+' | Source coverage: '+(d.latest_source_complete===true?'Source declares complete':'Unverified or partial')+' | '+d.warning;
    for(const report of d.reports){const a=document.createElement('article');line(a,'h3',report.title+' · '+report.status);line(a,'small',[report.lab_number,report.specimen,'Collected: '+(report.collected_at||'Not supplied'),'Reported: '+report.reported_at,'Revision '+report.revision].join(' | '));
    for(const o of report.observations){line(a,'p',o.parameter+': '+o.value+' '+o.unit+(o.reference_range?' | Ref: '+o.reference_range:''));}if(report.narrative)line(a,'pre',report.narrative);results.append(a);}}
    catch(e){status.textContent=e.message+' — no current results displayed; stored data may remain available.';}}
    f.onsubmit=e=>{e.preventDefault();load('refresh')};document.getElementById('read').onclick=()=>load('read');
    </script></body></html>"""
