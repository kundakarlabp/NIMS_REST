# Private NIMS REST catalogue connector

The separate NIMS REST web app on the same approved host provides `POST /api/v1/mcp/catalogue`. This stdio adapter exposes that service's report catalogue without Chrome, and serves no public listener. It returns up to 50 rows, with test name and source date only. It drops requisition identifiers, report links, PDFs and upstream errors. The catalogue route makes no PDF requests, creates no download tokens and writes nothing to Drive. The response states whether NIMS echoed the requested CR and whether the catalogue may be capped. The catalogue does not establish complete patient results or laboratory values.

## Before enabling

- Confirm that NIMS IT approves this specific approved host, clinician authentication, audit and retention policy, recipient ChatGPT workspace and mobile interface for identifiable records. Patient CRs are identifiable and must not be entered in an unapproved chat.
- Test the tunnel, tool and clinician identity on synthetic data first. Use the OpenAI Secure MCP Tunnel only if the approved workspace can attach it. This does not require a public MCP endpoint.
- Start the existing REST web app on localhost port 8000. The web app retains its own patient-access gate. Run the adapter in an isolated environment containing an approved MCP SDK version and httpx, and inject the same dedicated `NIMS_MCP_SERVICE_TOKEN` (at least 32 characters) into both processes through approved secret management. Keep the catalogue endpoint loopback-only or deny that path at the public ingress. The token is not a substitute for named clinician authorization and audit at the ChatGPT boundary.
- `NIMS_MCP_CATALOGUE_ENABLED` is off by default and separate from the web gate. Do not enable it before approval and acceptance testing. `python web/rest_mcp.py` runs over stdio only.

No files need to be published to Drive for this integration. Full-value or document access requires a separate documented NIMS source contract, authorization and validation.

## On-demand original PDF in the private web app

The default CR form lists the REST catalogue without fetching documents. The original-report action posts an expiring opaque handle bound to the exact CR and source row. The service rechecks that selection against the current catalogue, makes one original PDF request, and serves it only after the document itself confirms the CR. A matching CR does not establish specimen or accession equivalence. The selected-report path does not save files, upload to Drive, or return signed NIMS URLs. The explicitly labelled bulk option preserves the existing combined-download workflow. A report that requests NIMS sign-in stays in the signed-in NIMS workflow; there is no automatic login or bypass.

The ChatGPT connector still returns catalogue metadata only. Clinical activation remains off by default. A test against the live NIMS service is separate from fixture checks.
