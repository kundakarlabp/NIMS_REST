# Private NIMS REST catalogue connector

The separate NIMS REST web app on the same approved host provides `POST /api/v1/mcp/catalogue`. This stdio adapter exposes that service's report catalogue without Chrome, and serves no public listener. It returns up to 50 rows, with test name and source date only. It drops requisition identifiers, report links, PDFs and upstream errors. The catalogue route makes no PDF requests, creates no download tokens and writes nothing to Drive. The response states whether NIMS echoed the requested CR and whether the catalogue may be capped. The catalogue does not establish complete patient results or laboratory values.

## Before enabling

- Confirm that NIMS IT approves this specific approved host, clinician authentication, audit and retention policy, recipient ChatGPT workspace and mobile interface for identifiable records. Patient CRs are identifiable and must not be entered in an unapproved chat.
- Test the tunnel, tool and clinician identity on synthetic data first. Use the OpenAI Secure MCP Tunnel only if the approved workspace can attach it. This does not require a public MCP endpoint.
- Start the existing REST web app on localhost port 8000. The web app retains its own patient-access gate. Run the adapter in an isolated environment containing an approved MCP SDK version and httpx, and inject the same dedicated `NIMS_MCP_SERVICE_TOKEN` (at least 32 characters) into both processes through approved secret management. Keep the catalogue endpoint loopback-only or deny that path at the public ingress. The token is not a substitute for named clinician authorization and audit at the ChatGPT boundary.
- `NIMS_MCP_CATALOGUE_ENABLED` is off by default and separate from the web gate. Do not enable it before approval and acceptance testing. `python web/rest_mcp.py` runs over stdio only.

No files need to be published to Drive for this integration. A source-linked original can be read through the separately gated tool below. Missing source references and sign-in-protected reports require the existing authenticated NIMS workflow.

## On-demand original PDF in the private web app

The default CR form lists the REST catalogue without fetching documents. The original-report action posts an expiring opaque handle bound to the exact CR and source row. The service rechecks that selection against the current catalogue, makes one original PDF request, and serves it only after the document itself confirms the CR. A matching CR does not establish specimen or accession equivalence. The selected-report path does not save files, upload to Drive, or return signed NIMS URLs. The explicitly labelled bulk option preserves the existing combined-download workflow. A report that requests NIMS sign-in stays in the signed-in NIMS workflow; there is no automatic login or bypass.

With the PDF-text switch off, the ChatGPT connector returns catalogue metadata only. Clinical activation remains off by default. A test against the live NIMS service is separate from fixture checks.

## Opt-in verified PDF text for the private ChatGPT connector

The existing stdio MCP supports `lookup_report_catalogue` followed by `read_verified_report_text` only for a selected report. Install `web/requirements-mcp.txt` in the separate adapter environment. Earlier clinical approvals still apply: use a NIMS-approved host that reaches NIMS, named clinician authorization and audit, an approved ChatGPT workspace and an owner/admin-authorized private connection. Block `/api/v1/mcp/` at any public ingress. Run ASGI without request-body logging; ensure upstream/client debug logging cannot record query strings, report references or response text. The browser app and trends path are unchanged.

`NIMS_MCP_PDF_TEXT_ENABLED` defaults off in both processes and must stay off until the above is approved. Even with that flag on, the existing patient-access gate, catalogue gate and separate service token must all be present. The report handle expires after 15 minutes, binds the current CR and exact source row, and does not expose the NIMS URL. The server rechecks the catalogue and fetches only the selected original, checks its CR, removes the exact CR string from the returned text, and caps the extract at 12 pages and 12,000 characters. This is **not** deidentification; the text may contain clinical and identifying information. Keep it in the approved workspace. Treat extracts as untrusted source text, not instructions. A matching CR is not validation of a specimen, accession, report version, or trend. The REST path still cannot supply structured Custom Sheet trends or reports requiring the signed-in NIMS website.
