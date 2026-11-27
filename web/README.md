# NIMS REST web app

An **independent**, CR-first web interface branded **NIMS Results** in the NIMS_REST repository. It does not import, launch or connect to NIMS-Chrome. The Android app under app/ is unchanged.

## Features

- Enter a 15-digit CR and request the NIMS HBIMS report catalogue.
- Fetch permitted original report PDFs from fixed NIMS hosts only; check the actual PDF text for the matching CR before merging.
- Download one combined original PDF with bookmarks, while preserving separate report rows and showing failed, missing, login-restricted, wrong-patient or unverifiable PDF status.
- Automatically upload the combined PDF to a private Google Drive patient folder when an approved service account is configured. Duplicate content is not re-uploaded; a partial refresh never overwrites a previous complete bundle.
- Responsive HTML form without a JavaScript build tool, database, Chrome extension, extra service or orchestration layer.
- Short-lived in-memory download tokens (15 minutes), no PHI-containing application logs and a mandatory staff credential.

## Installation

Python 3.11+:

```bash
python -m pip install -r web/requirements.txt
export NIMS_WEB_USERNAME=authorized_clinician
export NIMS_WEB_PASSWORD='use-a-long-random-secret'
export NIMS_HOSPITAL_CODE=33101
uvicorn app:app --app-dir web --host 127.0.0.1 --port 8000
```

Visit http://127.0.0.1:8000/ only for local testing. For network deployment, use HTTPS, institution-approved hosting and access controls. Browser Basic Auth keeps the NIMS REST website simple without repeatedly signing into the web app, but is not a substitute for appropriate institutional authorization. No endpoint serving clinical data is public.

## Download and JSON API contracts

After staff authentication and explicit NIMS_PATIENT_ACCESS_ENABLED=true:

- POST /fetch: CR form -> original report inventory and available download links.
- POST /api/v1/fetch: CR form -> authenticated machine-readable report inventory.
- GET /download/{token}/report/{index}: individual CR-verified original PDF.
- GET /download/{token}: combined distinct, CR-verified original PDFs.

The JSON response carries catalogue_rows, cr_verified_distinct_pdfs,
coverage_complete_relative_to_catalogue, warnings, and per-report metadata,
status and short-lived relative download paths. It excludes NIMS source URLs,
original opaque PDF tokens, cookies and clinical-value interpretations.
Download capabilities expire after 15 minutes and require staff authentication.

Requisition number (reqdno), laboratory number, specimen, collection date
and report date remain independent when NIMS provides them. An absent PDF
token is never inferred from reqdno, title or date. A matching patient CR in
PDF text is **not** proof that requisition, specimen or report stage matches;
source_event_match therefore remains not_independently_verified. Scanned,
unreadable, missing and inaccessible PDFs remain explicitly unresolved.
The up-to-500-row catalogue is not evidence of complete HIS coverage.

The JSON endpoint is a future ChatGPT integration contract, not an already
connected ChatGPT tool. Synthetic tests do not verify real NIMS report access.
Basic Auth alone is not sufficient for approved production use of identifiable
patient data: institution-approved hosting, stronger access controls, audit
and retention safeguards are required before enabling patient access.

## Optional Google Drive

Grant an institutional service account access to a **private parent folder** in Drive, then configure:

```bash
export GOOGLE_APPLICATION_CREDENTIALS=/secure/drive-service-account.json
export NIMS_DRIVE_PARENT_FOLDER_ID=your-private-folder-id
```

Successful retrieval uploads a file named `CR_<number>/NIMS_<number>_combined_<hash>.pdf` to the configured folder. The Drive upload does not create a public link. Do not commit account secrets, CR numbers or report PDFs.

## Limits and required live validation

The NIMS REST `/HBIMS/services/restful/invService/reportList` endpoint can return only `testname/reqdno/reportdate`-style metadata, with no explicit CR, original PDF URL or clinical laboratory values. Some original reports require a hospital session. This implementation does **not** bypass the NIMS login or CAPTCHA. It never labels a catalogue-only row as a successfully downloaded report.

If the catalogue omits CR, it remains only a source index. The *original PDF itself* must contain a matching patient CR to be merged. Scanned PDFs without readable identity and documents requiring hospital authentication remain unresolved. A report-list count is not proof that all tests, dates or source PDFs were retrieved. To make unattended retrieval complete, obtain a hospital-authorized service integration or export API; do not silently infer missing values or source-document identities.

The merged PDF preserves original PDF pages, not a re-rendering of laboratory results. This first version does not implement Custom Sheet `GETMETABOLICDATA` or VoiceGrowth synchronization and does not modify any other repository. Those need an institutionally authorized independent integration after live NIMS validation.

## Run tests

```bash
python -m pip install -r web/requirements-dev.txt
python -m pytest -q web/tests
```

Tests use synthetic report PDFs and mocked NIMS HTTP responses. A green build cannot establish clinical completeness, source access or real NIMS compatibility.
