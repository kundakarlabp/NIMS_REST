"""Private, read-only ChatGPT access to NIMS Results.

A connected client authenticates once through its configured bearer credential;
there is no additional web username/password for each patient lookup.
Public link sharing is a separate, default-disabled, five-minute capability.
"""
from __future__ import annotations

import hashlib
import hmac
import io
import os
import re
import time
from urllib.parse import urlsplit

import httpx
from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.responses import JSONResponse, Response
from pydantic import BaseModel
from pypdf import PdfReader

router = APIRouter()
CR_PATTERN = re.compile(r"^\d{15}$")
MAX_TEXT_CHARS = 200_000
MAX_PAGE_CHARS = 20_000
SHARE_TTL_SECONDS = 300


class ChatGptLookup(BaseModel):
    cr: str
    include_text: bool = True
    include_share_links: bool = False


def require_chatgpt_connection(request: Request) -> None:
    """A private service credential, not a second clinician login."""
    from app import patient_access_enabled
    if not patient_access_enabled():
        raise HTTPException(503, "Clinical retrieval is disabled pending approval")
    secret = os.environ.get("NIMS_CHATGPT_API_TOKEN", "")
    if len(secret) < 32:
        raise HTTPException(503, "ChatGPT connection is not configured")
    scheme, _, supplied = request.headers.get("Authorization", "").partition(" ")
    if scheme.lower() != "bearer" or not hmac.compare_digest(supplied, secret):
        raise HTTPException(401, "Authorized connection required", headers={"WWW-Authenticate": "Bearer"})


def share_enabled() -> bool:
    return os.environ.get("NIMS_LINK_SHARING_ENABLED", "").lower() == "true"


def protected(response):
    from app import protect
    response = protect(response)
    response.headers["X-Robots-Tag"] = "noindex, nofollow, noarchive"
    return response


def public_share_url(path: str) -> str:
    """Construct full links only from trusted deployment configuration."""
    base = os.environ.get("NIMS_PUBLIC_BASE_URL", "").strip().rstrip("/")
    parsed = urlsplit(base)
    if (parsed.scheme != "https" or not parsed.hostname or parsed.username or
            parsed.password or parsed.query or parsed.fragment or parsed.path or
            parsed.port not in (None, 443)):
        raise HTTPException(503, "Approved HTTPS public URL is not configured")
    return base + path


def source_pages(pdf_bytes: bytes, budget: int) -> tuple[list[dict], int, bool]:
    """Readable source text, with page identity. No model-derived lab values."""
    pages = []
    truncated = False
    try:
        reader = PdfReader(io.BytesIO(pdf_bytes), strict=False)
        total = len(reader.pages)
        for number, page in enumerate(reader.pages, start=1):
            if budget <= 0:
                truncated = True
                break
            raw = page.extract_text() or ""
            if not raw.strip():
                truncated = True  # Scanned/empty page; text export is incomplete.
            allotted = min(MAX_PAGE_CHARS, budget)
            text = raw[:allotted]
            truncated = truncated or len(raw) > allotted
            pages.append({"page": number, "text": text})
            budget -= len(text)
        if len(pages) < total:
            truncated = True
        return pages, budget, truncated
    except Exception:
        return [], budget, True


def clinical_inventory(result, *, include_text: bool = True, token: str = "", link_access: bool = False) -> dict:
    """Identity-checked documents only; never invent missing clinical values."""
    from app import public_inventory
    inventory = public_inventory(result)
    inventory["cr_number"] = result.cr
    inventory["source_text_type"] = "extracted_original_pdf_text_not_clinically_adjudicated"
    inventory["reports"] = [dict(row) for row in inventory["reports"]]
    inventory["source_documents"] = []
    budget = MAX_TEXT_CHARS
    for index, pdf in sorted(result.documents.items()):
        if not pdf:
            continue
        pages, budget, truncated = source_pages(pdf, budget) if include_text else ([], budget, False)
        document = {
            "report_index": index,
            "sha256": hashlib.sha256(pdf).hexdigest(),
            "patient_cr_verified_in_pdf": True,
            "exact_requisition_specimen_stage_match": False,
            "pages": pages,
            "text_truncated": truncated,
        }
        if link_access and token:
            document["temporary_pdf_path"] = public_share_url(f"/share/{token}/report/{index}")
        inventory["source_documents"].append(document)
    if include_text and any(item["text_truncated"] for item in inventory["source_documents"]):
        inventory["warnings"] = list(inventory["warnings"]) + [
            "Some source text was truncated or unreadable; download the original document for independent verification."
        ]
    if link_access and token:
        inventory["share_expires_seconds"] = SHARE_TTL_SECONDS
        inventory["temporary_results_path"] = public_share_url(f"/share/{token}/results")
        if result.pdf:
            inventory["temporary_combined_pdf_path"] = public_share_url(f"/share/{token}")
    return inventory


@router.post("/api/v1/chatgpt/retrieve", dependencies=[Depends(require_chatgpt_connection)])
def retrieve_for_chatgpt(body: ChatGptLookup):
    """Private API for a connector: request CR, receive verified source evidence."""
    from app import remember, retrieve
    if not CR_PATTERN.fullmatch(body.cr):
        raise HTTPException(422, "A 15-digit CR number is required")
    if body.include_share_links:
        if not share_enabled():
            raise HTTPException(409, "Temporary link sharing is disabled")
        public_share_url("/share/configuration-check")
    try:
        with httpx.Client(timeout=httpx.Timeout(30, connect=10), follow_redirects=False) as client:
            result = retrieve(body.cr, client)
    except PermissionError:
        raise HTTPException(502, "NIMS report source requires authentication")
    except (ValueError, httpx.HTTPError):
        raise HTTPException(502, "NIMS source retrieval or identity validation failed")
    token = remember(result) if body.include_share_links else ""
    return protected(JSONResponse(clinical_inventory(
        result,
        include_text=body.include_text,
        token=token,
        link_access=body.include_share_links,
    )))


def shared_result(token: str):
    """Validate bearer-in-link capability; never mint one from a CR alone."""
    from app import download_lock, downloads, patient_access_enabled
    if not patient_access_enabled() or not share_enabled():
        raise HTTPException(503, "Temporary report sharing is disabled")
    with download_lock:
        stored = downloads.get(token)
        if not stored or time.monotonic() - stored[0] >= SHARE_TTL_SECONDS:
            raise HTTPException(404, "Report link has expired")
        return stored[1]


@router.get("/share/{token}/results")
def shared_readable_results(token: str):
    result = shared_result(token)
    return protected(JSONResponse(clinical_inventory(result)))


@router.get("/share/{token}/report/{index}")
def shared_original(token: str, index: int):
    result = shared_result(token)
    pdf = result.documents.get(index)
    if pdf is None:
        raise HTTPException(404, "Verified original report not found")
    return protected(Response(pdf, media_type="application/pdf", headers={
        "Content-Disposition": f'attachment; filename="NIMS_original_report_{index}.pdf"',
    }))


@router.get("/share/{token}")
def shared_bundle(token: str):
    result = shared_result(token)
    if not result.pdf:
        raise HTTPException(404, "Combined original PDF not available")
    return protected(Response(result.pdf, media_type="application/pdf", headers={
        "Content-Disposition": 'attachment; filename="NIMS_combined_reports.pdf"',
    }))
