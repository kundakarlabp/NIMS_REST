# Free independent hosting: Render (preview deployment)

This deployment is independent of NIMS-Chrome, Railway, and the existing Oracle staging VM.

## Free deployment

1. Open https://dashboard.render.com/ and connect the GitHub account that owns the **private** `kundakarlabp/NIMS_REST` repository. Authorize access only to that repository.
2. Choose **New → Blueprint** and select `kundakarlabp/NIMS_REST` on `main`. Render reads the repository-root `render.yaml`.
3. Review that **nims-rest-results** is **Free**, with root directory `web`, Python runtime, build `pip install -r requirements.txt`, and startup `uvicorn app:app --host 0.0.0.0 --port $PORT`.
4. Enter `NIMS_WEB_USERNAME` and a long random `NIMS_WEB_PASSWORD` in Render's private environment-variable fields when prompted. **Never commit credentials to GitHub or send them in chat.**
5. Deploy, then verify the assigned HTTPS `*.onrender.com/health` endpoint returns `{"status":"ok"}`. The homepage should challenge for staff credentials. Do not test with real patient CRs until institutional authorization and data-hosting review are complete.

## Free-tier limitations

- Render Free web instances sleep after 15 minutes without incoming traffic. The first request after sleep may take about a minute.
- The instance has limited RAM and CPU. Large report collections can exhaust memory or take a long time; the app has no background job queue.
- The filesystem is ephemeral; in-memory merged-PDF downloads disappear after restarts, redeploys, or sleep.
- The web app has staff authentication but **NIMS REST may provide only metadata**. This host does not bypass hospital login, obtain missing signed PDFs, or guarantee all results are captured.
- Avoid storing or processing identifiable clinical records on any third-party free tier without documented NIMS institutional approval, acceptable data-processing terms and region, and an approved retention policy.

## Existing Oracle Always Free VM

A self-managed Oracle Always Free instance is another zero-incremental-compute-cost option, and generally better for a continuously available internal clinical service if hosting policies allow it. But the existing NIMS CMV staging instance also runs a database and other services, so **do not deploy this app there without checking headroom, TLS, resource usage and isolation**.

## Verification and rollback

- The new deployment changes only the files in `NIMS_REST`.
- Health: `GET /health`. Access test: `GET /` must require staff credentials.
- Synthetic validation: `python -m pytest -q web/tests`.
- Revert the Render Blueprint or disable the Render service if it is unstable. NIMS-Chrome and VoiceGrowth are unaffected.

Google Drive remains optional. A service account and an institutionally approved **private** Drive folder are required before enabling it; this Blueprint deliberately does not provision these secrets.
