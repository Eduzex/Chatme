package com.example.data.util

import android.content.Context
import android.net.Uri
import android.util.Log
import android.webkit.MimeTypeMap
import com.google.android.gms.tasks.Tasks
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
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

    fun fileUrl(fileId: String) = "$STORAGE_BASE/file/${Uri.encode(fileId)}"
    fun thumbUrl(fileId: String) = "$STORAGE_BASE/thumb/${Uri.encode(fileId)}"
    fun isStorageUrl(url: String) = url.startsWith(STORAGE_BASE)

    /** Extract vault fileId from a Worker file/thumb URL, or null. */
    fun fileIdFromUrl(url: String): String? {
        if (!isStorageUrl(url)) return null
        val path = Uri.parse(url).pathSegments ?: return null
        return if (path.size >= 2 && (path[0] == "file" || path[0] == "thumb")) path[1] else null
    }

    /**
     * Safe download filename: strips any path, control/unsafe chars and
     * leading dots, never blank, and ensures an extension matching [mimeType]
     * when the name has none. UI download code should use this + setMimeType.
     */
    fun sanitizeDownloadFileName(rawName: String?, mimeType: String?): String {
        var name = rawName.orEmpty()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\u0000-\\u001F\\u007F<>:\"|?*]"), "_")
            .trim()
            .trimStart('.')
            .trim()
        if (name.isBlank() || name == "..") name = "chatme-download"
        val hasExtension = name.substringAfterLast('.', "").let {
            it.isNotBlank() && it.length <= 10 && it.all { c -> c.isLetterOrDigit() }
        }
        if (!hasExtension) {
            val ext = mimeType?.let {
                MimeTypeMap.getSingleton().getExtensionFromMimeType(it.lowercase())
            }
            if (!ext.isNullOrBlank()) name = "$name.$ext"
        }
        return name.take(180)
    }

    /** MIME type for a filename extension, or null if unknown. */
    fun mimeTypeForFileName(fileName: String?): String? {
        val ext = fileName.orEmpty().substringAfterLast('.', "").lowercase()
        if (ext.isBlank()) return null
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
    }

    // Short in-memory token cache so image loading does not stampede Firebase.
    @Volatile private var cachedToken: String? = null
    @Volatile private var cachedTokenAtMs: Long = 0L
    @Volatile private var cachedTokenUid: String? = null

    suspend fun getFirebaseToken(forceRefresh: Boolean = false): String? {
        val uid = Firebase.auth.currentUser?.uid ?: run {
            cachedToken = null
            cachedTokenUid = null
            return null
        }
        val cached = cachedToken
        if (!forceRefresh && cached != null && cachedTokenUid == uid &&
            System.currentTimeMillis() - cachedTokenAtMs < 45 * 60_000L
        ) {
            return cached
        }
        return try {
            val token = Firebase.auth.currentUser
                ?.getIdToken(forceRefresh)?.await()?.token
            if (token != null) {
                cachedToken = token
                cachedTokenAtMs = System.currentTimeMillis()
                cachedTokenUid = uid
            }
            token
        } catch (e: CancellationException) {
            throw e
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
        val uid = Firebase.auth.currentUser?.uid ?: return null
        val cached = cachedToken
        if (cached != null && cachedTokenUid == uid &&
            System.currentTimeMillis() - cachedTokenAtMs < 45 * 60_000L
        ) {
            return cached
        }
        return try {
            val user = Firebase.auth.currentUser ?: return null
            val token = Tasks.await(user.getIdToken(false), 15, TimeUnit.SECONDS)?.token
            if (token != null) {
                cachedToken = token
                cachedTokenAtMs = System.currentTimeMillis()
                cachedTokenUid = uid
            }
            token
        } catch (e: Exception) {
            null
        }
    }

    /** Short-lived signed URL for external players; never shown in the UI. */
    suspend fun signedUrl(fileId: String): String? = withContext(Dispatchers.IO) {
        try {
            var token = getFirebaseToken() ?: return@withContext null
            repeat(2) { attempt ->
                val request = Request.Builder()
                    .url("$STORAGE_BASE/sign/${Uri.encode(fileId)}?ttl=3600")
                    .addHeader("Authorization", "Bearer $token")
                    .get()
                    .build()
                val result = httpClient.newCall(request).execute().use { res ->
                    when {
                        res.isSuccessful ->
                            JSONObject(res.body?.string().orEmpty())
                                .optString("url").ifBlank { null }
                        res.code == 401 && attempt == 0 -> "RETRY_401"
                        else -> null
                    }
                }
                if (result != "RETRY_401") return@withContext result
                token = getFirebaseToken(forceRefresh = true) ?: return@withContext null
            }
            null
        } catch (e: CancellationException) {
            throw e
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
            code == 503 -> IOException("Storage abhi setup nahi hua hai, thodi der baad try karo")
            code == 401 -> Exception("Login expire ho gaya, app dobara kholo")
            message.isNotBlank() && code < 500 -> Exception(message)
            code >= 500 -> IOException("storage $code")
            else -> Exception("File bhejna fail ho gaya ($code), dobara try karo")
        }
    }

    private suspend fun <T> retry(times: Int = 4, block: suspend () -> T): T {
        var delayMs = 1000L
        repeat(times - 1) {
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                delay(delayMs)
                delayMs *= 2
            }
        }
        return block()
    }

    /**
     * POST with a fresh (cached/refreshing) Firebase token per call, so a
     * long upload never dies on the 1-hour token expiry; one forced refresh
     * + retry on 401. Returns (statusCode, body).
     */
    private suspend fun postAuthed(
        url: String,
        bodyBytes: ByteArray,
        contentType: String,
        byteCount: Int = bodyBytes.size
    ): Pair<Int, String> {
        var token = getFirebaseToken()
            ?: throw Exception("Login expire ho gaya, app dobara kholo")
        repeat(2) { attempt ->
            val req = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $token")
                .post(
                    bodyBytes.toRequestBody(
                        contentType.toMediaTypeOrNull(), 0, byteCount
                    )
                )
                .build()
            val result = httpClient.newCall(req).execute().use { res ->
                res.code to res.body?.string().orEmpty()
            }
            if (result.first != 401 || attempt == 1) return result
            token = getFirebaseToken(forceRefresh = true)
                ?: throw Exception("Login expire ho gaya, app dobara kholo")
        }
        throw IOException("unreachable")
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
            if (getFirebaseToken() == null) {
                return@withContext Result.failure(
                    Exception("Login expire ho gaya, app dobara kholo")
                )
            }
            val rawName = getFileNameFromUri(context, uri)
            val mimeType = context.contentResolver.getType(uri)
                ?: mimeTypeForFileName(rawName)
                ?: "application/octet-stream"
            val fileName = sanitizeDownloadFileName(rawName, mimeType)

            // Size check BEFORE copying anything into cache.
            val declaredSize = queryUriSize(context, uri)
            if (declaredSize != null && declaredSize > MAX_FILE_SIZE) {
                return@withContext Result.failure(Exception("File 500MB se badi hai"))
            }

            // Work from a local file so chunking/retry is exact for any Uri.
            val filePath = uri.path
            val localFile: File = if (uri.scheme == "file" && filePath != null) {
                File(filePath)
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

            // 1) init
            val initJson = JSONObject().apply {
                put("name", fileName)
                put("mime_type", mimeType)
                put("size_bytes", fileSize)
                put("chunk_count", chunkCount)
                if (!chatId.isNullOrBlank()) put("chat_id", chatId)
            }.toString().toByteArray(Charsets.UTF_8)
            val fileId = retry {
                val (code, body) = postAuthed(
                    "$STORAGE_BASE/upload-init", initJson, "application/json"
                )
                if (code !in 200..299) throw friendlyError(code, body)
                JSONObject(body).optString("file_id").ifBlank {
                    throw IOException("upload-init: no file_id")
                }
            }

            // 2) chunks (exactly 19MB except last, retry-safe, fresh token each)
            localFile.inputStream().buffered().use { input ->
                val buffer = ByteArray(minOf(CHUNK_SIZE, fileSize).toInt())
                for (index in 0 until chunkCount) {
                    val expected = minOf(CHUNK_SIZE, fileSize - index * CHUNK_SIZE).toInt()
                    var read = 0
                    while (read < expected) {
                        val n = input.read(buffer, read, expected - read)
                        if (n < 0) break
                        read += n
                    }
                    if (read != expected) {
                        throw IOException("File upload ke beech me badal gayi, dobara try karo")
                    }
                    retry {
                        val (code, body) = postAuthed(
                            "$STORAGE_BASE/upload-chunk?file_id=${Uri.encode(fileId)}&index=$index",
                            buffer, "application/octet-stream", byteCount = read
                        )
                        if (code !in 200..299) throw friendlyError(code, body)
                    }
                    onProgress?.invoke((index + 1).toFloat() / chunkCount)
                }
            }

            // 3) complete (a lost success response must not fail the upload)
            val completeJson = JSONObject().put("file_id", fileId).toString()
                .toByteArray(Charsets.UTF_8)
            retry {
                val (code, body) = postAuthed(
                    "$STORAGE_BASE/upload-complete", completeJson, "application/json"
                )
                val alreadyComplete = code == 409 ||
                    body.contains("already", ignoreCase = true)
                if (code !in 200..299 && !alreadyComplete) {
                    throw friendlyError(code, body)
                }
            }

            Log.d(TAG, "Uploaded via storage worker: size=$fileSize chunks=$chunkCount")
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
        } catch (e: CancellationException) {
            throw e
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
            httpClient.newCall(request).execute().use { response ->
                response.isSuccessful
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error sending FCM via backend", e)
            false
        }
    }

    /** Deletes stale upload_/voice_ temp files older than a day. Call on app start. */
    fun cleanupStaleTempFiles(context: Context) {
        try {
            val cutoff = System.currentTimeMillis() - 24 * 60 * 60_000L
            context.cacheDir.listFiles()?.forEach { f ->
                if ((f.name.startsWith("upload_") || f.name.startsWith("voice_") ||
                        f.name.startsWith("chatme-backup-")) &&
                    f.lastModified() < cutoff
                ) {
                    f.delete()
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun queryUriSize(context: Context, uri: Uri): Long? {
        val filePath = uri.path
        if (uri.scheme == "file" && filePath != null) {
            val f = File(filePath)
            return if (f.exists()) f.length() else null
        }
        return try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                if (idx != -1 && cursor.moveToFirst() && !cursor.isNull(idx)) {
                    cursor.getLong(idx).takeIf { it >= 0 }
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun getFileNameFromUri(context: Context, uri: Uri): String {
        var name = ""
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1 && cursor.moveToFirst()) {
                    name = cursor.getString(nameIndex).orEmpty()
                }
            }
        } catch (_: Exception) {
        }
        if (name.isBlank()) name = uri.lastPathSegment.orEmpty()
        return name.ifBlank { "attachment" }
    }

    private fun createTempFileFromUri(context: Context, uri: Uri): File? {
        var file: File? = null
        return try {
            val inputStream = context.contentResolver.openInputStream(uri) ?: return null
            val tmp = File.createTempFile("upload_", ".tmp", context.cacheDir)
            file = tmp
            inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    // Bounded copy: abort (and clean up) past the size cap even
                    // if the provider lied about / omitted the declared size.
                    val buffer = ByteArray(128 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > MAX_FILE_SIZE) {
                            throw IOException("File 500MB se badi hai")
                        }
                        output.write(buffer, 0, n)
                    }
                }
            }
            tmp
        } catch (e: Exception) {
            file?.delete()
            null
        }
    }
}
