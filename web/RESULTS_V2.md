# Longitudinal NIMS Results — prototype, not approved for patient use

The existing Android app and web/app.py remain unchanged. This branch adds a separate FastAPI service, persistent report revisions, CR-first dashboard, and a private stdio MCP bridge. The only runnable source without institution-approved credentials is explicitly synthetic.

## Local synthetic validation

```sh
python -m pip install -r web/requirements-results.txt
python -m pytest -q web/tests/test_longitudinal.py web/tests/test_source_mapping.py
NIMS_RESULTS_MODE=demo uvicorn longitudinal:app --app-dir web --host 127.0.0.1 --port 8000 --no-access-log
```

Open http://127.0.0.1:8000 and enter 000000000000000. Refresh twice; the second refresh should add no duplicate revisions. Stored results survive service restart. Demo database must remain separate from any live database.

## Source contract (NOT established at NIMS)

Obtain an authorized NIMS service/export integration supporting server-side access to structured clinical values, microbiology and report identity. The existing reportList returns catalogue metadata and is not a substitute. An approved adapter must return the Bundle schema in longitudinal.py, with a verified CR, stable report ID, revision, timezone-qualified report time, explicit coverage, observations and narrative. No fabricated values or inferred report identifiers. Verify original reports separately before representing parsed content as clinically complete.

## Production gates

- Institution authorization, approved data-processing environment and network access.
- Approved structured export URL, host and token; validate against permitted test records.
- Encrypted private volume, retention/deletion, backups, operational auditing, access logging without patient identifiers, and security review.
- Authenticated HTTPS/OAuth gateway enforcing clinician identity and patient permissions. Prototype uses one service token and explicit CR allowlist; not a multi-user access-control implementation.
- For the web dashboard, an approved SSO gateway can inject the service token after authorization, removing the need for a separate password. Never embed the token in frontend JavaScript.
- The MCP bridge is stdio only until an approved remote OAuth resource server and connector are configured. No public MCP listener. No connector is currently registered.
- Separate live and demo databases. Do not enable approved mode until every gate passes.
- Run the tests plus an end-to-end real-source validation. Synthetic success does not prove NIMS access, completeness or clinical accuracy.

Environment variables in approved mode: NIMS_RESULTS_MODE=approved, NIMS_RESULTS_ACCESS_TOKEN, NIMS_RESULTS_ALLOWED_CRS, NIMS_RESULTS_DB, NIMS_RESULTS_DASHBOARD_ORIGIN, NIMS_APPROVED_EXPORT_URL, NIMS_APPROVED_EXPORT_HOST, NIMS_APPROVED_EXPORT_TOKEN. Never commit their real values.

MCP tool refresh_patient_results updates the same database used by the dashboard. get_stored_patient_results returns the most recent stored revisions and last successful sync. There is no scheduled polling or clinical interpretation; the current design refreshes on request.

## Source mapping from the existing NIMS Results repository

The independent pure mapper in `source_mapping.py` follows the documented NIMS-Chrome Custom Sheet capture contract (`groups`, `rows`, `valuesByDate`) and observed reportList catalogue fields. It does not access the hospital network, use session cookies, or derive a PDF URL from a requisition number. An approved export may optionally supply `custom_sheet_capture` (CR-confirmed object) and `report_list_capture` (array). The service validates these alongside the approved Bundle, records mapped evidence atomically with its sync receipt, and exposes `latest_source_captures` separately from normalized versioned reports. Missing capture data is not silently carried into the latest response. An explicit mismatch rejects the entire refresh. Unknown or missing date semantics, specimen IDs and document links are not guessed. A catalogue row without its own CR remains unconfirmed metadata. Source text, flags, zero values and repeated culture entries remain distinct.

This is a mapping contract for an institution-approved adapter, not evidence that a login-free NIMS source exists. Raw capture data must originate from a permitted integration. The original-PDF downloader in `web/app.py` is unchanged. It can only retrieve documents with accessible source references and independently verified patient identity. No inferred PDF links or clinical value claims are made.
