package com.example.data.util

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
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

/**
 * ChatMe storage client.
 *
 * Media goes to Kuldeep's ChatMe Backup Cloud vault, but the app never sees
 * the vault address or its API key: every request goes to the chatme-storage
 * Cloudflare Worker with the user's Firebase ID token, and the Worker holds
 * the vault key as a secret. Stored message URLs point at the Worker only.
 */
object ChatMeCloudClient {

    private const val TAG = "ChatMeCloudClient"

    /** Hidden-API storage proxy (Cloudflare Worker). No key in the app. */
    const val STORAGE_BASE = "https://chatme-storage.abhishekraxel.workers.dev"

    /** Legacy push-notification backend (not storage). */
    private const val PUSH_BASE_URL = "https://app-fijq9ap4p8n5.appmedo.com"

    private const val CHUNK_SIZE = 19L * 1024 * 1024 // vault requires exactly 19MB chunks
    private const val MAX_FILE_SIZE = 500L * 1024 * 1024

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(180, TimeUnit.SECONDS)
        .build()

    fun fileUrl(fileId: String) = "$STORAGE_BASE/file/$fileId"
    fun thumbUrl(fileId: String) = "$STORAGE_BASE/thumb/$fileId"
    fun isStorageUrl(url: String) = url.startsWith(STORAGE_BASE)

    /** Extract vault fileId from a Worker file/thumb URL, or null. */
    fun fileIdFromUrl(url: String): String? {
        if (!isStorageUrl(url)) return null
        val path = Uri.parse(url).pathSegments ?: return null
        return if (path.size >= 2 && (path[0] == "file" || path[0] == "thumb")) path[1] else null
    }

    suspend fun getFirebaseToken(): String? {
        return try {
            Firebase.auth.currentUser?.getIdToken(false)?.await()?.token
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch Firebase ID token", e)
            null
        }
    }

    /**
     * Blocking token fetch for OkHttp interceptors / DownloadManager setup.
     * Must not be called on the main thread.
     */
    fun getFirebaseTokenBlocking(): String? {
        return try {
            val user = Firebase.auth.currentUser ?: return null
            Tasks.await(user.getIdToken(false), 15, TimeUnit.SECONDS)?.token
        } catch (e: Exception) {
            null
        }
    }

    /** Short-lived signed URL for external players; never shown in the UI. */
    suspend fun signedUrl(fileId: String): String? = withContext(Dispatchers.IO) {
        try {
            val token = getFirebaseToken() ?: return@withContext null
            val request = Request.Builder()
                .url("$STORAGE_BASE/sign/$fileId?ttl=3600")
                .addHeader("Authorization", "Bearer $token")
                .get()
                .build()
            httpClient.newCall(request).execute().use { res ->
                if (!res.isSuccessful) return@use null
                JSONObject(res.body?.string().orEmpty()).optString("url").ifBlank { null }
            }
        } catch (e: Exception) {
            Log.e(TAG, "signedUrl failed", e)
            null
        }
    }

    private fun friendlyError(code: Int, body: String): Exception {
        val message = try {
            JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
        } catch (_: Exception) {
            ""
        }
        return when {
            code == 503 -> Exception("Storage abhi setup nahi hua hai, thodi der baad try karo")
            code == 401 -> Exception("Login expire ho gaya, app dobara kholo")
            message.isNotBlank() && code < 500 -> Exception(message)
            code >= 500 -> IOException("storage $code")
            else -> Exception("File bhejna fail ho gaya ($code), dobara try karo")
        }
    }

    private suspend fun <T> retry(times: Int = 4, block: () -> T): T {
        var delayMs = 1000L
        repeat(times - 1) {
            try {
                return block()
            } catch (e: IOException) {
                delay(delayMs)
                delayMs *= 2
            }
        }
        return block()
    }

    suspend fun uploadFile(
        context: Context,
        uri: Uri,
        mediaCategory: String = "auto",
        chatId: String? = null,
        onProgress: ((Float) -> Unit)? = null
    ): Result<ChatMeFileResult> = withContext(Dispatchers.IO) {
        var tempFile: File? = null
        try {
            val token = getFirebaseToken()
                ?: return@withContext Result.failure(
                    Exception("Login expire ho gaya, app dobara kholo")
                )
            val mimeType = context.contentResolver.getType(uri) ?: "application/octet-stream"
            val fileName = getFileNameFromUri(context, uri)

            // Work from a local file so chunking/retry is exact for any Uri.
            val localFile: File = if (uri.scheme == "file" && uri.path != null) {
                File(uri.path!!)
            } else {
                tempFile = createTempFileFromUri(context, uri)
                    ?: return@withContext Result.failure(Exception("File padh nahi paya"))
                tempFile
            }
            val fileSize = localFile.length()
            if (fileSize <= 0L) {
                return@withContext Result.failure(Exception("File khaali hai"))
            }
            if (fileSize > MAX_FILE_SIZE) {
                return@withContext Result.failure(Exception("File 500MB se badi hai"))
            }
            val chunkCount = maxOf(1, ((fileSize + CHUNK_SIZE - 1) / CHUNK_SIZE).toInt())

            fun authRequest(url: String) = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $token")

            // 1) init
            val initJson = JSONObject().apply {
                put("name", fileName)
                put("mime_type", mimeType)
                put("size_bytes", fileSize)
                put("chunk_count", chunkCount)
                if (!chatId.isNullOrBlank()) put("chat_id", chatId)
            }
            val fileId = retry {
                val req = authRequest("$STORAGE_BASE/upload-init")
                    .post(initJson.toString().toRequestBody("application/json".toMediaTypeOrNull()))
                    .build()
                httpClient.newCall(req).execute().use { res ->
                    val body = res.body?.string().orEmpty()
                    if (!res.isSuccessful) throw friendlyError(res.code, body)
                    JSONObject(body).optString("file_id").ifBlank {
                        throw IOException("upload-init: no file_id")
                    }
                }
            }

            // 2) chunks (exactly 19MB except last, retry-safe)
            localFile.inputStream().buffered().use { input ->
                val buffer = ByteArray(CHUNK_SIZE.toInt())
                for (index in 0 until chunkCount) {
                    val expected = minOf(CHUNK_SIZE, fileSize - index * CHUNK_SIZE).toInt()
                    var read = 0
                    while (read < expected) {
                        val n = input.read(buffer, read, expected - read)
                        if (n < 0) break
                        read += n
                    }
                    val chunkBytes = buffer.copyOf(read)
                    retry {
                        val req = authRequest("$STORAGE_BASE/upload-chunk?file_id=$fileId&index=$index")
                            .post(chunkBytes.toRequestBody("application/octet-stream".toMediaTypeOrNull()))
                            .build()
                        httpClient.newCall(req).execute().use { res ->
                            if (!res.isSuccessful) {
                                throw friendlyError(res.code, res.body?.string().orEmpty())
                            }
                        }
                    }
                    onProgress?.invoke((index + 1).toFloat() / chunkCount)
                }
            }

            // 3) complete
            retry {
                val req = authRequest("$STORAGE_BASE/upload-complete")
                    .post(
                        JSONObject().put("file_id", fileId).toString()
                            .toRequestBody("application/json".toMediaTypeOrNull())
                    )
                    .build()
                httpClient.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) {
                        throw friendlyError(res.code, res.body?.string().orEmpty())
                    }
                }
            }

            Log.d(TAG, "Uploaded via storage worker: fileId=$fileId size=$fileSize chunks=$chunkCount")
            Result.success(
                ChatMeFileResult(
                    fileId = fileId,
                    fileName = fileName,
                    mimeType = mimeType,
                    fileSize = fileSize,
                    duration = 0L,
                    fileUrl = fileUrl(fileId),
                    streamUrl = fileUrl(fileId),
                    downloadUrl = fileUrl(fileId),
                    thumbnailUrl = thumbUrl(fileId)
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Storage upload failed", e)
            Result.failure(e)
        } finally {
            tempFile?.delete()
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
                .url("$PUSH_BASE_URL/api/v1/notifications/send")
                .addHeader("Authorization", "Bearer $token")
                .post(jsonBody.toString().toRequestBody("application/json".toMediaTypeOrNull()))
                .build()
            val response = httpClient.newCall(request).execute()
            val success = response.isSuccessful
            response.close()
            success
        } catch (e: Exception) {
            Log.e(TAG, "Error sending FCM via backend", e)
            false
        }
    }

    private fun getFileNameFromUri(context: Context, uri: Uri): String {
        var name = "attachment"
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1 && cursor.moveToFirst()) {
                    cursor.getString(nameIndex)?.let { name = it }
                }
            }
        } catch (_: Exception) {
        }
        if (name == "attachment") uri.lastPathSegment?.let { name = it }
        return name
    }

    private fun createTempFileFromUri(context: Context, uri: Uri): File? {
        return try {
            val inputStream = context.contentResolver.openInputStream(uri) ?: return null
            val file = File.createTempFile("upload_", ".tmp", context.cacheDir)
            inputStream.use { input ->
                FileOutputStream(file).use { output -> input.copyTo(output) }
            }
            file
        } catch (e: Exception) {
            null
        }
    }
}
