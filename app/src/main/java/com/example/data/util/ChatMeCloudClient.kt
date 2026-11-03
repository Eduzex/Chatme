package com.example.data.util

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

data class ChatMeFileResult(
    val fileId: String,
    val fileName: String,
    val mimeType: String,
    val fileSize: Long,
    val duration: Long = 0L,
    val fileUrl: String,
    val streamUrl: String,
    val downloadUrl: String,
    val thumbnailUrl: String
)

object ChatMeCloudClient {

    private const val TAG = "ChatMeCloudClient"
    const val BASE_URL = "https://app-fijq9ap4p8n5.appmedo.com"
    private const val SUPABASE_URL = "https://pzgpxeetiomooydwkhyw.supabase.co"
    private const val SUPABASE_ANON_KEY = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6InB6Z3B4ZWV0aW9tb295ZHdraHl3Iiwicm9sZSI6ImFub24iLCJpYXQiOjE3OTM2MTcyODIsImV4cCI6MjEwOTE5MzI4Mn0.ddZwaUoeOzRzkNgYTAIdBFHP-kvsCWWOeECnWe5T9Fw"
    private const val STORAGE_BUCKET = "chatme_media"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private suspend fun getFirebaseToken(): String? {
        return try {
            val user = Firebase.auth.currentUser
            user?.getIdToken(false)?.await()?.token
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch Firebase ID token", e)
            null
        }
    }

    suspend fun uploadFile(
        context: Context,
        uri: Uri,
        mediaCategory: String = "auto"
    ): Result<ChatMeFileResult> = withContext(Dispatchers.IO) {
        try {
            val contentResolver = context.contentResolver
            val rawMimeType = contentResolver.getType(uri) ?: "application/octet-stream"
            val fileName = getFileNameFromUri(context, uri)
            val fileSize = getFileSizeFromUri(context, uri)

            if (fileSize > 100 * 1024 * 1024) {
                return@withContext Result.failure(Exception("File size exceeds 100MB limit"))
            }

            val currentUserId = Firebase.auth.currentUser?.uid ?: "anonymous"

            val detectedCategory = when {
                mediaCategory != "auto" -> mediaCategory
                rawMimeType.startsWith("video/") -> "video"
                rawMimeType.startsWith("image/") -> "image"
                rawMimeType.startsWith("audio/") -> "audio"
                else -> "document"
            }

            val prefix = when (detectedCategory) {
                "video" -> "cm_vid"
                "image" -> "cm_img"
                "audio" -> "cm_aud"
                else -> "cm_doc"
            }
            val randomId = UUID.randomUUID().toString().replace("-", "").take(8)
            val fileId = "${prefix}_${randomId}"
            val sanitizedFileName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val storageSubPath = "${detectedCategory}s/$currentUserId/${fileId}_$sanitizedFileName"

            Log.d(TAG, "Uploading directly to Supabase Storage: $STORAGE_BUCKET/$storageSubPath")

            // Read file bytes
            val fileBytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return@withContext Result.failure(Exception("Unable to read file"))

            // 1. Upload binary file to Supabase Storage
            val uploadUrl = "$SUPABASE_URL/storage/v1/object/$STORAGE_BUCKET/$storageSubPath"
            val storageRequestBody = fileBytes.toRequestBody(rawMimeType.toMediaTypeOrNull())

            val storageRequest = Request.Builder()
                .url(uploadUrl)
                .addHeader("apikey", SUPABASE_ANON_KEY)
                .addHeader("Authorization", "Bearer $SUPABASE_ANON_KEY")
                .addHeader("Content-Type", rawMimeType)
                .addHeader("x-upsert", "true")
                .post(storageRequestBody)
                .build()

            val storageResponse = httpClient.newCall(storageRequest).execute()
            val storageResponseBody = storageResponse.body?.string().orEmpty()
            Log.d(TAG, "Supabase Storage response code: ${storageResponse.code}, body: $storageResponseBody")

            if (!storageResponse.isSuccessful) {
                return@withContext Result.failure(
                    Exception("Storage upload failed (${storageResponse.code}): $storageResponseBody")
                )
            }

            // Public direct access URL
            val publicFileUrl = "$SUPABASE_URL/storage/v1/object/public/$STORAGE_BUCKET/$storageSubPath"

            // 2. Insert metadata into chatme_files table
            try {
                val metadataJson = JSONObject().apply {
                    put("original_name", fileName)
                    put("client_detected_type", detectedCategory)
                    put("uploaded_via", "chatme_android")
                }

                val rowPayload = JSONObject().apply {
                    put("file_id", fileId)
                    put("file_name", fileName)
                    put("file_type", detectedCategory)
                    put("mime_type", rawMimeType)
                    put("file_size", fileSize)
                    put("storage_path", publicFileUrl)
                    put("bucket_id", STORAGE_BUCKET)
                    put("user_id", currentUserId)
                    put("thumbnail_url", publicFileUrl)
                    put("processing_status", "completed")
                    put("is_public", true)
                    put("metadata", metadataJson)
                }

                val restUrl = "$SUPABASE_URL/rest/v1/chatme_files"
                val restRequest = Request.Builder()
                    .url(restUrl)
                    .addHeader("apikey", SUPABASE_ANON_KEY)
                    .addHeader("Authorization", "Bearer $SUPABASE_ANON_KEY")
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Prefer", "return=minimal")
                    .post(rowPayload.toString().toRequestBody("application/json".toMediaTypeOrNull()))
                    .build()

                val restResponse = httpClient.newCall(restRequest).execute()
                Log.d(TAG, "chatme_files insert response: ${restResponse.code}")
                restResponse.close()
            } catch (e: Exception) {
                Log.w(TAG, "Optional chatme_files metadata insert skipped: ${e.message}")
            }

            val fileResult = ChatMeFileResult(
                fileId = fileId,
                fileName = fileName,
                mimeType = rawMimeType,
                fileSize = fileSize,
                duration = 0L,
                fileUrl = publicFileUrl,
                streamUrl = publicFileUrl,
                downloadUrl = publicFileUrl,
                thumbnailUrl = publicFileUrl
            )

            Log.d(TAG, "File uploaded successfully: $publicFileUrl")
            Result.success(fileResult)
        } catch (e: Exception) {
            Log.e(TAG, "ChatMe Cloud upload critical exception", e)
            Result.failure(e)
        }
    }

    suspend fun sendPushNotification(
        targetUserId: String? = null,
        targetUserIds: List<String>? = null,
        title: String,
        body: String,
        data: Map<String, String> = emptyMap()
    ): Boolean = withContext(Dispatchers.IO) {
        if (targetUserId == null && targetUserIds.isNullOrEmpty()) return@withContext false

        try {
            val token = getFirebaseToken() ?: return@withContext false
            val jsonBody = JSONObject().apply {
                if (targetUserId != null) put("targetUserId", targetUserId)
                if (targetUserIds != null) put("targetUserIds", org.json.JSONArray(targetUserIds))
                put("title", title)
                put("body", body)
                put("data", JSONObject(data))
            }

            val request = Request.Builder()
                .url("$BASE_URL/api/v1/notifications/send")
                .addHeader("Authorization", "Bearer $token")
                .post(jsonBody.toString().toRequestBody("application/json".toMediaTypeOrNull()))
                .build()

            val response = httpClient.newCall(request).execute()
            val success = response.isSuccessful
            Log.d(TAG, "Notification status for $targetUserId / batch: $success")
            response.close()
            success
        } catch (e: Exception) {
            Log.e(TAG, "Error sending FCM via backend", e)
            false
        }
    }

    private fun getFileNameFromUri(context: Context, uri: Uri): String {
        var name = "attachment"
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (nameIndex != -1 && cursor.moveToFirst()) {
                name = cursor.getString(nameIndex)
            }
        }
        return name
    }

    private fun getFileSizeFromUri(context: Context, uri: Uri): Long {
        var size = 0L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val sizeIndex = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
            if (sizeIndex != -1 && cursor.moveToFirst()) {
                size = cursor.getLong(sizeIndex)
            }
        }
        return size
    }

    private fun createTempFileFromUri(context: Context, uri: Uri): File? {
        return try {
            val inputStream = context.contentResolver.openInputStream(uri) ?: return null
            val file = File.createTempFile("upload_", ".tmp", context.cacheDir)
            val outputStream = FileOutputStream(file)
            inputStream.copyTo(outputStream)
            inputStream.close()
            outputStream.close()
            file
        } catch (e: Exception) {
            null
        }
    }
}
