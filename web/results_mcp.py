"""Private MCP bridge. Run over stdio for local validation only.

For remote access, put this server behind an institution-approved OAuth
resource server; never publish an unauthenticated MCP listener.
"""
import os
import re

import httpx
from mcp.server.fastmcp import FastMCP

mcp = FastMCP("NIMS Results")
CR = re.compile(r"[0-9]{15}")


def call(action, cr):
    if not CR.fullmatch(cr):
        raise ValueError("CR must contain exactly 15 digits")
    token = os.getenv("NIMS_RESULTS_ACCESS_TOKEN", "")
    if len(token) < 32:
        raise RuntimeError("Private results service credential not configured")
    # Fixed loopback endpoint. No caller-controlled URL or credentials.
    with httpx.Client(timeout=90, follow_redirects=False, trust_env=False) as client:
        response = client.post("http://127.0.0.1:8000/api/results/" + action,
                               json={"cr": cr}, headers={"Authorization": "Bearer " + token})
    if response.status_code != 200:
        raise RuntimeError("Results request failed; no current results verified")
    return response.json()


@mcp.tool()
def refresh_patient_results(cr: str) -> dict:
    """Fetch approved source results and update the patient's dashboard atomically.
    Read-only with respect to hospital HIS. Partial coverage must be disclosed."""
    return call("refresh", cr)


@mcp.tool()
def get_stored_patient_results(cr: str) -> dict:
    """Read previously verified source reports, with last-successful-sync and coverage status."""
    return call("read", cr)


if __name__ == "__main__":
    mcp.run(transport="stdio")
