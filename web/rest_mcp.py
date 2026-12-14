"""Chrome-free, read-only stdio adapter for the existing NIMS REST web service.

Run only on an institution-approved host. Disabled by default. The outer
ChatGPT workspace/tunnel approval is separate from this local credential.
"""
import os
import re

import httpx
from mcp.server.fastmcp import FastMCP

mcp = FastMCP("NIMS REST Report Catalogue")
ENDPOINT = "http://127.0.0.1:8000/api/v1/fetch"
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
        "catalogue_rows": len(reports),
        "rows_returned": min(len(reports), limit),
        "truncated": len(reports) > limit,
        "reports": [
            {"test": clean(row.get("title"), 140), "source_date": clean(row.get("date"), 40),
             "pdf_status": clean(row.get("status"), 40)}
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
    username = os.getenv("NIMS_WEB_USERNAME", "")
    password = os.getenv("NIMS_WEB_PASSWORD", "")
    if not username or len(password) < 16:
        return {"status": "not_configured"}
    try:
        with httpx.Client(timeout=40, follow_redirects=False, trust_env=False) as client:
            response = client.post(ENDPOINT, data={"cr": cr}, auth=(username, password))
            response.raise_for_status()
            return {"status": "ok", **sanitize_inventory(response.json())}
    except (httpx.HTTPError, KeyError, TypeError, ValueError, AttributeError):
        return {"status": "unavailable", "message": "No report catalogue was retrieved."}


if __name__ == "__main__":
    mcp.run(transport="stdio")
