# Private NIMS REST catalogue connector

The separate NIMS REST web app on the same approved host provides `POST /api/v1/fetch`. This stdio adapter exposes that service's report catalogue without Chrome, and serves no public listener. It returns up to 50 rows, with test name, source date and PDF status only. It drops requisition identifiers, report links, PDFs and upstream errors. The upstream lookup may retrieve PDFs internally; the adapter does not send them to chat. The catalogue does not establish complete patient results or laboratory values.

## Before enabling

- Confirm that NIMS IT approves this specific approved host, clinician authentication, audit and retention policy, recipient ChatGPT workspace and mobile interface for identifiable records. Patient CRs are identifiable and must not be entered in an unapproved chat.
- Test the tunnel, tool and clinician identity on synthetic data first. Use the OpenAI Secure MCP Tunnel only if the approved workspace can attach it. This does not require a public MCP endpoint.
- Start the existing REST web app on localhost port 8000. The web app retains its own patient-access gate. Run the adapter in an isolated environment containing an approved MCP SDK version and httpx, and inject the local web credentials through approved secret management.
- `NIMS_MCP_CATALOGUE_ENABLED` is off by default and separate from the web gate. Do not enable it before approval and acceptance testing. `python web/rest_mcp.py` runs over stdio only.

No files need to be published to Drive for this integration. Full-value or document access requires a separate documented NIMS source contract, authorization and validation.
