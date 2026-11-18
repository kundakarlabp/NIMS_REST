"""Optional private Google Drive upload; never called unless a verified PDF exists."""
import hashlib
import io
import os

def upload_combined_pdf(cr: str, pdf: bytes, rows: list[dict]) -> str:
    parent = os.getenv("NIMS_DRIVE_PARENT_FOLDER_ID", "").strip()
    credentials_path = os.getenv("GOOGLE_APPLICATION_CREDENTIALS", "").strip()
    if not parent or not credentials_path:
        return "Not configured"
    from google.oauth2 import service_account
    from googleapiclient.discovery import build
    from googleapiclient.http import MediaIoBaseUpload

    creds = service_account.Credentials.from_service_account_file(
        credentials_path, scopes=["https://www.googleapis.com/auth/drive"]
    )
    api = build("drive", "v3", credentials=creds, cache_discovery=False)

    def existing(folder, name, mime=None):
        safe_name = name.replace("\\", "\\\\").replace("'", "\\'")
        q = f"'{folder}' in parents and name = '{safe_name}' and trashed = false"
        if mime:
            q += f" and mimeType = '{mime}'"
        found = api.files().list(q=q, fields="files(id),nextPageToken", page_size=3).execute()
        items = found.get("files", [])
        if len(items) != 1:
            if items:
                raise ValueError("Ambiguous Google Drive patient folder")
            return None
        return items[0]["id"]

    name = "CR_" + cr
    folder = existing(parent, name, "application/vnd.google-apps.folder")
    if not folder:
        folder = api.files().create(body={
            "name": name, "mimeType": "application/vnd.google-apps.folder",
            "parents": [parent]
        }, fields="id").execute()["id"]

    # Content-hash filenames avoid overwriting an earlier, more complete bundle.
    filename = f"NIMS_{cr}_combined_{hashlib.sha256(pdf).hexdigest()[:12]}.pdf"
    if not existing(folder, filename):
        api.files().create(body={"name": filename, "parents": [folder]},
            media_body=MediaIoBaseUpload(io.BytesIO(pdf), mimetype="application/pdf", resumable=False),
            fields="id").execute()
    return "Saved in configured private Drive patient folder"
