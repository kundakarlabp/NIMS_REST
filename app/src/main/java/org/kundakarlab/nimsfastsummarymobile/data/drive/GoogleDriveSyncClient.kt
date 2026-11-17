package org.kundakarlab.nimsfastsummarymobile.data.drive

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.kundakarlab.nimsfastsummarymobile.data.rest.DownloadedReportPdf
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed class DriveAuthOutcome {
    data class Authorized(val accessToken: String) : DriveAuthOutcome()
    data class NeedsConsent(val pendingIntent: PendingIntent) : DriveAuthOutcome()
}

data class DriveSyncResult(
    val rootFolderId: String,
    val patientFolderId: String,
    val patientFolderName: String,
    val patientFolderUrl: String,
    val uploadedFiles: List<String>
)

class GoogleDriveSyncClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()
) {
    suspend fun requestDriveAccessToken(activity: Activity): DriveAuthOutcome {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
            .build()

        return suspendCancellableCoroutine { cont ->
            Identity.getAuthorizationClient(activity)
                .authorize(request)
                .addOnSuccessListener { result ->
                    if (!cont.isActive) return@addOnSuccessListener
                    val token = result.accessToken
                    val pending = result.pendingIntent
                    when {
                        result.hasResolution() && pending != null -> cont.resume(DriveAuthOutcome.NeedsConsent(pending))
                        !token.isNullOrBlank() -> cont.resume(DriveAuthOutcome.Authorized(token))
                        else -> cont.resumeWithException(IllegalStateException("Google Drive did not return an access token."))
                    }
                }
                .addOnFailureListener { err ->
                    if (cont.isActive) cont.resumeWithException(err)
                }
        }
    }

    fun extractAccessTokenFromIntent(activity: Activity, intent: Intent?): String? {
        if (intent == null) return null
        return Identity.getAuthorizationClient(activity)
            .getAuthorizationResultFromIntent(intent)
            .accessToken
    }

    suspend fun uploadPatientBundle(
        accessToken: String,
        crNo: String,
        summaryJson: String,
        chatGptBrief: String,
        pdfs: List<DownloadedReportPdf>,
        onProgress: (step: String, completed: Int, total: Int) -> Unit = { _, _, _ -> }
    ): DriveSyncResult = withContext(Dispatchers.IO) {
        val cleanCr = crNo.filter(Char::isDigit)
        require(cleanCr.length == 15) { "Valid 15-digit CR number required for Drive folder sync." }
        val totalSteps = 2 + pdfs.size
        var completed = 0

        onProgress("Preparing Google Drive folder NIMS_REST/CR_$cleanCr…", completed, totalSteps)
        val rootFolderId = findOrCreateFolder(accessToken, ROOT_FOLDER_NAME, parentId = null)
        val patientFolderName = "CR_$cleanCr"
        val patientFolderId = findOrCreateFolder(accessToken, patientFolderName, parentId = rootFolderId)

        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val uploadedNames = mutableListOf<String>()

        val jsonName = "nims_rest_summary_${cleanCr}_$timestamp.json"
        onProgress("Uploading $jsonName…", completed, totalSteps)
        uploadMultipartFile(
            accessToken = accessToken,
            folderId = patientFolderId,
            fileName = jsonName,
            mimeType = "application/json",
            bytes = summaryJson.toByteArray(Charsets.UTF_8)
        )
        uploadedNames += jsonName
        completed += 1

        val briefName = "chatgpt_clinical_brief_${cleanCr}_$timestamp.txt"
        onProgress("Uploading $briefName…", completed, totalSteps)
        uploadMultipartFile(
            accessToken = accessToken,
            folderId = patientFolderId,
            fileName = briefName,
            mimeType = "text/plain",
            bytes = chatGptBrief.toByteArray(Charsets.UTF_8)
        )
        uploadedNames += briefName
        completed += 1

        pdfs.forEach { pdf ->
            val pdfName = pdf.fileName.ifBlank { "report_${pdf.reportId}.pdf" }
            onProgress("Uploading $pdfName…", completed, totalSteps)
            uploadMultipartFile(
                accessToken = accessToken,
                folderId = patientFolderId,
                fileName = pdfName,
                mimeType = "application/pdf",
                bytes = pdf.bytes
            )
            uploadedNames += pdfName
            completed += 1
        }

        onProgress("Uploaded ${uploadedNames.size} file(s) to Drive.", totalSteps, totalSteps)
        DriveSyncResult(
            rootFolderId = rootFolderId,
            patientFolderId = patientFolderId,
            patientFolderName = patientFolderName,
            patientFolderUrl = "https://drive.google.com/drive/folders/$patientFolderId",
            uploadedFiles = uploadedNames
        )
    }

    private fun findOrCreateFolder(accessToken: String, name: String, parentId: String?): String {
        val escaped = name.replace("'", "\\'")
        val parentClause = if (parentId.isNullOrBlank()) "'root' in parents" else "'$parentId' in parents"
        val query = "mimeType='$FOLDER_MIME' and trashed=false and name='$escaped' and $parentClause"
        val url = DRIVE_FILES_API.toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("fields", "files(id,name)")
            .addQueryParameter("pageSize", "5")
            .build()

        val existingRequest = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        httpClient.newCall(existingRequest).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("Google Drive lookup failed (${response.code}): ${extractApiError(body)}")
            }
            val files = JSONObject(body).optJSONArray("files")
            if (files != null && files.length() > 0) {
                val id = files.optJSONObject(0)?.optString("id").orEmpty()
                if (id.isNotBlank()) return id
            }
        }

        val metadata = JSONObject()
            .put("name", name)
            .put("mimeType", FOLDER_MIME)
        if (!parentId.isNullOrBlank()) {
            metadata.put("parents", JSONArray().put(parentId))
        }

        val createRequest = Request.Builder()
            .url(DRIVE_FILES_API)
            .header("Authorization", "Bearer $accessToken")
            .post(metadata.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        httpClient.newCall(createRequest).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("Google Drive folder creation failed (${response.code}): ${extractApiError(body)}")
            }
            return JSONObject(body).getString("id")
        }
    }

    private fun uploadMultipartFile(
        accessToken: String,
        folderId: String,
        fileName: String,
        mimeType: String,
        bytes: ByteArray
    ): String {
        val metadata = JSONObject()
            .put("name", fileName)
            .put("parents", JSONArray().put(folderId))
            .toString()

        val multipartBody = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(metadata.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .addPart(bytes.toRequestBody(mimeType.toMediaType()))
            .build()

        val request = Request.Builder()
            .url(DRIVE_UPLOAD_API)
            .header("Authorization", "Bearer $accessToken")
            .post(multipartBody)
            .build()

        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("Drive upload failed for $fileName (${response.code}): ${extractApiError(body)}")
            }
            return JSONObject(body).optString("id")
        }
    }

    private fun extractApiError(raw: String): String {
        return runCatching {
            JSONObject(raw).optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
        }.getOrNull() ?: raw.take(180)
    }

    companion object {
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val ROOT_FOLDER_NAME = "NIMS_REST"
        private const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private const val DRIVE_FILES_API = "https://www.googleapis.com/drive/v3/files"
        private const val DRIVE_UPLOAD_API = "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id,name"
    }
}
