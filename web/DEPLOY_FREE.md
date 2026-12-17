# Render Free: safe preview deployment

This is a **standalone NIMS_REST web app**. It does not connect to NIMS-Chrome, Railway, VoiceGrowth or the Android app.

## Initial deployment (preview only)

1. Link the private GitHub repository `kundakarlabp/NIMS_REST` to the confirmed Render workspace.
2. Deploy the `main` branch using the root `render.yaml` Blueprint on the **Free** plan.
3. Leave `NIMS_PATIENT_ACCESS_ENABLED=false`. No staff secrets or hospital credentials are needed for the initial deployment.
4. Visit the Render HTTPS URL. `GET /health` should return `status: ok` and `scope: process_liveness_only` (with the installed app.py Git blob fingerprint); the homepage displays a **preview-only** notice with the CR form disabled.
5. Confirm `POST /fetch` and `GET /download/anything` both return HTTP **503**, even when credentials are supplied.

The backend uses a default-off switch: if `NIMS_PATIENT_ACCESS_ENABLED` is absent or anything other than `true`, clinical retrieval and downloads are disabled. It cannot upload to Drive in preview mode because Drive upload runs only after an allowed fetch.

## Private-repository connection requirement

Render Free can deploy this Python service without additional hosting charges,
but Render must first have access to the private GitHub repository
kundakarlabp/NIMS_REST. On 27 November 2026 the connector reported the
private repository URL as unfetchable, and no Render service was created.
Grant the existing Render GitHub integration access to this specific private
repository in Render account settings (do not make the repository public).
Then deploy main with patient access OFF. The initial health and preview
checks below are the acceptance gate, not proof of NIMS clinical retrieval.

The OCI CMV trial service is unrelated: do not reuse its clinical credentials,
database or allocation/backup infrastructure for this downloader.

## Do not enable patient data yet

Before changing the flag, verify institutional permission, data residency, authentication and network egress. The Render Free environment is a prototype only; it sleeps when idle, has limited memory and ephemeral storage. A hospital-authorized NIMS service/API access path is required to retrieve protected original PDFs; the app never bypasses the NIMS login or CAPTCHA.

After the security review, configure `NIMS_WEB_USERNAME` and `NIMS_WEB_PASSWORD` privately in the Render service, then deliberately set `NIMS_PATIENT_ACCESS_ENABLED=true`. Separately verify one approved synthetic or controlled test CR. No secrets, patient reports or cookies should enter GitHub.

Google Drive is optional and also requires institutionally authorized private-folder credentials; none are provisioned by the preview Blueprint.

## Tests

```sh
python -m pip install -r web/requirements-dev.txt
python -m pytest -q web/tests
```

The tests use mocked NIMS HTTP and synthetic PDFs. They do not establish that any real NIMS report can be retrieved.

## Rollback

Set `NIMS_PATIENT_ACCESS_ENABLED=false` to stop future patient-data requests without changing the code. Existing in-memory bundles are short-lived, and the safe preview blocks download endpoints.
