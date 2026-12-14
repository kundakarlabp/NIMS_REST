"""Chrome-free, read-only stdio adapter for the existing NIMS REST web service.

Run only on an institution-approved host. Disabled by default. The outer
ChatGPT workspace/tunnel approval is separate from this local credential.
"""
import os
import re

import httpx
from mcp.server.fastmcp import FastMCP

mcp = FastMCP("NIMS REST Report Catalogue")
ENDPOINT = "http://127.0.0.1:8000/api/v1/mcp/catalogue"
CR_PATTERN = re.compile(r"[0-9]{15}", re.ASCII)


def sanitize_inventory(payload):
    """Return limited report metadata; never return links, source IDs, or PDFs."""
    reports = payload["reports"]
    if not isinstance(reports, list):
        raise ValueError("Invalid inventory")
    def clean(value, cap):
        return re.sub(r"[\x00-\x1f\x7f]", " ", value)[:cap] if isinstance(value, str) else ""
    # Cap the number of rows sent to chat and say explicitly when truncated.
    limit = 50
    return {
        "source": "NIMS REST report catalogue; does not contain lab values",
        "catalogue_rows": payload["catalogue_rows"],
        "catalogue_may_be_capped": payload.get("catalogue_may_be_capped") is True,
        "catalogue_cr_evidence": "matched" if payload.get("catalogue_cr_evidence") == "matched" else "no CR returned",
        "rows_returned": min(len(reports), limit),
        "truncated": payload.get("truncated") is True or len(reports) > limit,
        "reports": [
            {"test": clean(row.get("test"), 140), "source_date": clean(row.get("source_date"), 40),
             "pdf_reference": (
                 row["pdf_reference"] if row.get("pdf_reference") in
                 ("source_reference_present", "not_returned_by_rest") else "unknown"
             )}
            for row in reports[:limit]
        ],
    }


@mcp.tool(annotations={"readOnlyHint": True, "destructiveHint": False, "openWorldHint": False})
def lookup_report_catalogue(cr: str) -> dict:
    """List report metadata for a CR in an approved workspace. No results values or PDF links."""
    if not CR_PATTERN.fullmatch(cr):
        return {"status": "invalid_cr", "message": "Enter exactly 15 digits."}
    if os.getenv("NIMS_MCP_CATALOGUE_ENABLED", "").strip().lower() != "true":
        return {"status": "disabled", "message": "This connector is not enabled for clinical data."}
    token = os.getenv("NIMS_MCP_SERVICE_TOKEN", "").strip()
    if len(token) < 32:
        return {"status": "not_configured"}
    try:
        with httpx.Client(timeout=40, follow_redirects=False, trust_env=False) as client:
            response = client.post(ENDPOINT, data={"cr": cr}, headers={"Authorization": "Bearer " + token})
            response.raise_for_status()
            return {"status": "ok", **sanitize_inventory(response.json())}
    except (httpx.HTTPError, KeyError, TypeError, ValueError, AttributeError):
        return {"status": "unavailable", "message": "No report catalogue was retrieved."}


if __name__ == "__main__":
    mcp.run(transport="stdio")
