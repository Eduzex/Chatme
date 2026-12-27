package com.example.data.util

import android.content.Context
import android.net.Uri
import android.util.Log
import android.webkit.MimeTypeMap
import com.google.android.gms.tasks.Tasks
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.random.Random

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

    /** The ONLY host a Firebase ID token may ever be attached to (storage). */
    const val STORAGE_HOST = "chatme-storage.abhishekraxel.workers.dev"

    /** Legacy push-notification backend (not storage). */
    private const val PUSH_BASE_URL = "https://app-fijq9ap4p8n5.appmedo.com"

    private const val CHUNK_SIZE = 19L * 1024 * 1024 // vault requires exactly 19MB chunks
    private const val MAX_FILE_SIZE = 500L * 1024 * 1024

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(180, TimeUnit.SECONDS)
        // Manual retry() below owns retries; transport retry stacking on a
        // 19MB chunk POST can block for tens of minutes (audit P5).
        .retryOnConnectionFailure(false)
        .build()

    // Serialises whole uploads: at most one chunk stream in flight, so a
    // chat upload + avatar/status/backup upload cannot stack buffers (C2).
    private val uploadMutex = Mutex()

    fun fileUrl(fileId: String) = "$STORAGE_BASE/file/${Uri.encode(fileId)}"
    fun thumbUrl(fileId: String) = "$STORAGE_BASE/thumb/${Uri.encode(fileId)}"

    /**
     * True ONLY for https URLs whose host is exactly [STORAGE_HOST].
     * A prefix check would leak the Firebase ID token to lookalike hosts
     * such as `chatme-storage...workers.dev.evil.com` (audit S8), so the
     * URI is parsed and scheme + host compared exactly; user-info and
     * non-default ports are rejected too.
     */
    fun isStorageUrl(url: String): Boolean {
        if (url.isBlank()) return false
        val uri = try { Uri.parse(url) } catch (_: Exception) { return false }
        return isStorageUri(uri)
    }

    fun isStorageUri(uri: Uri): Boolean {
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (!uri.host.equals(STORAGE_HOST, ignoreCase = true)) return false
        if (!uri.userInfo.isNullOrEmpty()) return false
        val port = uri.port
        return port == -1 || port == 443
    }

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
            .replace(Regex("[\\u0000-\\u001F\\u007F<>:\"|?*\\u200B-\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]"), "_")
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
        if (name.length <= 180) return name
        // Truncate the stem, never the extension (audit S17).
        val dot = name.lastIndexOf('.')
        return if (dot > 0 && name.length - dot <= 11) {
            name.take(180 - (name.length - dot)) + name.substring(dot)
        } else {
            name.take(180)
        }
    }

    /** MIME type for a filename extension, or null if unknown. */
    fun mimeTypeForFileName(fileName: String?): String? {
        val ext = fileName.orEmpty().substringAfterLast('.', "").lowercase()
        if (ext.isBlank()) return null
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
    }

    // In-memory token cache so image loading does not stampede Firebase.
    // Expiry comes from the token's own `exp` claim (minus 5 min), NOT from
    // fetch time: getIdToken(false) can return a token already ~55 min old,
    // and caching that for another 45 min served expired tokens (audit B6).
    @Volatile private var cachedToken: String? = null
    @Volatile private var cachedTokenExpiresAtMs: Long = 0L
    @Volatile private var cachedTokenUid: String? = null
    private val tokenMutex = Mutex()

    private fun tokenExpiryMs(token: String): Long {
        val payload = token.split('.').getOrNull(1) ?: return 0L
        return try {
            val padded = payload + "=".repeat((4 - payload.length % 4) % 4)
            val json = String(
                Base64.decode(padded, Base64.URL_SAFE or Base64.NO_WRAP),
                Charsets.UTF_8
            )
            val expSec = JSONObject(json).optLong("exp", 0L)
            if (expSec > 0L) expSec * 1000L else 0L
        } catch (_: Exception) {
            0L
        }
    }

    private fun cacheToken(token: String, uid: String) {
        cachedToken = token
        cachedTokenUid = uid
        val exp = tokenExpiryMs(token)
        // Unknown exp: trust the cache only briefly.
        cachedTokenExpiresAtMs = if (exp > 0L) exp else
            System.currentTimeMillis() + 10 * 60_000L
    }

    private fun cachedTokenIfFresh(uid: String): String? {
        val cached = cachedToken ?: return null
        if (cachedTokenUid != uid) return null
        return if (System.currentTimeMillis() < cachedTokenExpiresAtMs - 5 * 60_000L) {
            cached
        } else {
            null
        }
    }

    /** Drops the cached token (call after a 401 before force-refreshing). */
    fun invalidateCachedToken() {
        cachedToken = null
        cachedTokenUid = null
        cachedTokenExpiresAtMs = 0L
    }

    suspend fun getFirebaseToken(forceRefresh: Boolean = false): String? {
        val uid = Firebase.auth.currentUser?.uid ?: run {
            invalidateCachedToken()
            return null
        }
        if (!forceRefresh) cachedTokenIfFresh(uid)?.let { return it }
        // Single-flight: concurrent image loads share one Firebase fetch.
        return tokenMutex.withLock {
            if (!forceRefresh) cachedTokenIfFresh(uid)?.let { return@withLock it }
            // Account may have switched while waiting for the lock.
            val user = Firebase.auth.currentUser
            if (user == null || user.uid != uid) return@withLock null
            try {
                val token = user.getIdToken(forceRefresh).await()?.token
                if (token != null) cacheToken(token, uid)
                token
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to fetch Firebase ID token", e)
                null
            }
        }
    }

    /**
     * Blocking token fetch for OkHttp interceptors / DownloadManager setup.
     * Must not be called on the main thread.
     */
    fun getFirebaseTokenBlocking(forceRefresh: Boolean = false): String? {
        val uid = Firebase.auth.currentUser?.uid ?: return null
        if (!forceRefresh) cachedTokenIfFresh(uid)?.let { return it }
        return try {
            val user = Firebase.auth.currentUser ?: return null
            if (user.uid != uid) return null
            val token = Tasks.await(
                user.getIdToken(forceRefresh), 15, TimeUnit.SECONDS
            )?.token
            if (token != null) cacheToken(token, uid)
            token
        } catch (e: Exception) {
            null
        }
    }

    /** Reads at most [maxBytes] of a response body (audit P5: unbounded). */
    private fun readBodyLimited(body: okhttp3.ResponseBody?, maxBytes: Int): String {
        if (body == null) return ""
        return body.byteStream().use { input ->
            val buffer = ByteArray(8192)
            val out = java.io.ByteArrayOutputStream()
            var total = 0
            while (total < maxBytes) {
                val n = input.read(buffer, 0, minOf(buffer.size, maxBytes - total))
                if (n < 0) break
                out.write(buffer, 0, n)
                total += n
            }
            out.toString(Charsets.UTF_8.name())
        }
    }

    /**
     * Executes [call] so coroutine cancellation actually cancels the OkHttp
     * call instead of leaving a blocking execute() uploading (audit B4).
     */
    private suspend fun executeCancellable(call: Call): Response =
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { try { call.cancel() } catch (_: Exception) {} }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) cont.resume(response) else response.close()
                }
            })
        }

    /**
     * Short-lived signed URL for external players; never shown in the UI.
     * TTL is 10 minutes (was 1 hour): a signed URL is a bearer capability
     * handed to other apps, so keep its life short (audit S16).
     */
    suspend fun signedUrl(fileId: String): String? = withContext(Dispatchers.IO) {
        try {
            var token = getFirebaseToken() ?: return@withContext null
            repeat(2) { attempt ->
                val request = Request.Builder()
                    .url("$STORAGE_BASE/sign/${Uri.encode(fileId)}?ttl=600")
                    .addHeader("Authorization", "Bearer $token")
                    .get()
                    .build()
                val result = executeCancellable(httpClient.newCall(request)).use { res ->
                    when {
                        res.isSuccessful ->
                            JSONObject(readBodyLimited(res.body, 16 * 1024))
                                .optString("url").ifBlank { null }
                        res.code == 401 && attempt == 0 -> "RETRY_401"
                        else -> null
                    }
                }
                if (result != "RETRY_401") return@withContext result
                invalidateCachedToken()
                token = getFirebaseToken(forceRefresh = true)
                    ?: return@withContext null
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "signedUrl failed", e)
            null
        }
    }

    /** HTTP failure carrying its status so retry() can decide (audit B5). */
    private class HttpStatusException(val code: Int, message: String) :
        IOException(message)

    private fun friendlyError(code: Int, body: String): Exception {
        // Never surface raw server text to the user (audit W4/L2); [body] is
        // only inspected by callers that need the already-complete signal.
        return when {
            code == 503 -> HttpStatusException(
                code, "Storage abhi setup nahi hua hai, thodi der baad try karo"
            )
            code == 401 -> Exception("Login expire ho gaya, app dobara kholo")
            code == 413 -> Exception("File bahut badi hai")
            code == 429 -> HttpStatusException(
                code, "Bahut zyada try ho gaya, thodi der baad try karo"
            )
            code >= 500 -> HttpStatusException(
                code, "Storage me dikkat hai, dobara try karo"
            )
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
                // Retry transport errors plus 408/429/5xx; other 4xx are
                // final (audit B5).
                if (e is HttpStatusException &&
                    e.code != 408 && e.code != 429 && e.code < 500
                ) {
                    throw e
                }
                delay(delayMs + Random.nextLong(0, 500))
                delayMs *= 2
            }
        }
        return block()
    }

    /**
     * Streams exactly [length] bytes of [file] starting at [offset] with a
     * small buffer, so a 19MB chunk never needs a 19MB heap buffer (C2).
     * A fresh body is created per attempt, so retries re-read from disk.
     */
    private class FileSegmentRequestBody(
        private val file: File,
        private val offset: Long,
        private val length: Long,
        private val mediaType: MediaType?
    ) : RequestBody() {
        override fun contentType(): MediaType? = mediaType
        override fun contentLength(): Long = length
        override fun writeTo(sink: BufferedSink) {
            FileInputStream(file).use { input ->
                var skipped = 0L
                while (skipped < offset) {
                    val n = input.skip(offset - skipped)
                    if (n <= 0L) {
                        if (input.read() < 0) break
                        skipped++
                    } else {
                        skipped += n
                    }
                }
                val buffer = ByteArray(128 * 1024)
                var remaining = length
                while (remaining > 0) {
                    val n = input.read(
                        buffer, 0, minOf(buffer.size.toLong(), remaining).toInt()
                    )
                    if (n < 0) throw IOException("File upload ke beech me badal gayi")
                    sink.write(buffer, 0, n)
                    remaining -= n
                }
            }
        }
    }

    /**
     * POST to the storage Worker with a fresh (cached/refreshing) Firebase
     * token per call, so a long upload never dies on the 1-hour token
     * expiry; one forced refresh + retry on 401. The token is attached
     * ONLY when [url] is exactly the storage host (audit S8).
     * Returns (statusCode, body).
     */
    private suspend fun postAuthed(
        url: String,
        bodyFactory: () -> RequestBody
    ): Pair<Int, String> {
        require(isStorageUrl(url)) { "Refusing to send token to non-storage host" }
        var token = getFirebaseToken()
            ?: throw Exception("Login expire ho gaya, app dobara kholo")
        repeat(2) { attempt ->
            val req = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer $token")
                .post(bodyFactory())
                .build()
            val result = executeCancellable(httpClient.newCall(req)).use { res ->
                res.code to readBodyLimited(res.body, 64 * 1024)
            }
            if (result.first != 401 || attempt == 1) return result
            invalidateCachedToken()
            token = getFirebaseToken(forceRefresh = true)
                ?: throw Exception("Login expire ho gaya, app dobara kholo")
        }
        throw IOException("unreachable")
    }

    private suspend fun postAuthed(
        url: String,
        bodyBytes: ByteArray,
        contentType: String
    ): Pair<Int, String> = postAuthed(url) {
        bodyBytes.toRequestBody(contentType.toMediaTypeOrNull())
    }

    suspend fun uploadFile(
        context: Context,
        uri: Uri,
        mediaCategory: String = "auto",
        chatId: String? = null,
        onProgress: ((Float) -> Unit)? = null
    ): Result<ChatMeFileResult> = withContext(Dispatchers.IO) {
        // One upload at a time process-wide (audit C2); a queued upload is
        // still cancellable while it waits for the mutex.
        uploadMutex.withLock {
        var tempFile: File? = null
        try {
            ensureActive()
            onProgress?.invoke(0f)
            if (getFirebaseToken() == null) {
                return@withContext Result.failure(
                    Exception("Login expire ho gaya, app dobara kholo")
                )
            }
            val rawName = getFileNameFromUri(context, uri)
            val declaredMime = context.contentResolver.getType(uri)
                ?: mimeTypeForFileName(rawName)
                ?: "application/octet-stream"
            // Never store active-content types inline (audit S13): a renamed
            // HTML/SVG must download as an opaque file, not render.
            val mimeType = when (declaredMime.lowercase().substringBefore(';').trim()) {
                "text/html", "application/xhtml+xml", "image/svg+xml",
                "text/javascript", "application/javascript" ->
                    "application/octet-stream"
                else -> declaredMime
            }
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
                // Typed failures (too big / no space / unreadable) reach the
                // user instead of one generic message (audit B20).
                val created = createTempFileFromUri(context, uri, declaredSize)
                tempFile = created
                created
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

            // 2) chunks (exactly 19MB except last, retry-safe, fresh token
            // each). Streamed from disk in 128KB pieces: no 19MB buffer.
            for (index in 0 until chunkCount) {
                ensureActive()
                val offset = index * CHUNK_SIZE
                val expected = minOf(CHUNK_SIZE, fileSize - offset)
                retry {
                    val (code, body) = postAuthed(
                        "$STORAGE_BASE/upload-chunk?file_id=${Uri.encode(fileId)}&index=$index"
                    ) {
                        FileSegmentRequestBody(
                            localFile, offset, expected,
                            "application/octet-stream".toMediaTypeOrNull()
                        )
                    }
                    if (code !in 200..299) throw friendlyError(code, body)
                }
                onProgress?.invoke((index + 1).toFloat() / chunkCount)
            }

            // 3) complete (a lost success response must not fail the upload)
            val completeJson = JSONObject().put("file_id", fileId).toString()
                .toByteArray(Charsets.UTF_8)
            retry {
                val (code, body) = postAuthed(
                    "$STORAGE_BASE/upload-complete", completeJson, "application/json"
                )
                // Only an explicit already-complete signal counts as
                // success; a bare 409 / any "already" text must not fake
                // a completed upload (audit B5).
                val alreadyComplete = code == 409 && (
                    body.contains("already_complete", ignoreCase = true) ||
                        body.contains("already completed", ignoreCase = true)
                    )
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
    }

    /**
     * Push by recipient uid only: the sender never reads the
     * recipient's FCM token. The external backend (appmedo) resolves
     * targetUserId(s) -> token server-side from the legacy public
     * users/{uid}.fcmToken (dual-written by
     * UserRepository.updateFcmToken; private/data alone is unreadable
     * to it and pushes silently never arrived).
     *
     * Backend contract (cannot be changed from the client): relay
     * [data] verbatim as FCM data fields, send with Android HIGH
     * priority, and prefer a data-only message (or notification+data)
     * so ChatMeMessagingService can render sender name + profile pic
     * via MessagingStyle even when the app is killed. To make that
     * possible regardless of how the backend maps fields, title/body
     * and the sender fields are duplicated inside data, and explicit
     * priority/channel hints ride at the top level; unknown fields
     * are ignored by a backend that does not use them.
     */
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
            val enrichedData = LinkedHashMap(data).apply {
                putIfAbsent("title", title)
                putIfAbsent("body", body)
                // Recipient binding lets the receiving service drop a
                // push delivered after an account switch.
                if (targetUserId != null) putIfAbsent("recipientId", targetUserId)
            }
            val jsonBody = JSONObject().apply {
                if (targetUserId != null) put("targetUserId", targetUserId)
                if (targetUserIds != null) put("targetUserIds", org.json.JSONArray(targetUserIds))
                put("title", title)
                put("body", body)
                // Hints for the backend's FCM payload: without HIGH
                // priority Android may defer/drop data messages for a
                // killed app; channelId keeps tray-rendered pushes on
                // the high-importance chat channel.
                put("priority", "high")
                put("androidPriority", "high")
                data["channelId"]?.let { put("channelId", it) }
                data["senderName"]?.let { put("senderName", it) }
                data["senderImage"]?.let { put("senderImage", it) }
                put("data", JSONObject(enrichedData as Map<*, *>))
            }
            val request = Request.Builder()
                .url("$PUSH_BASE_URL/api/v1/notifications/send")
                .addHeader("Authorization", "Bearer $token")
                .post(jsonBody.toString().toRequestBody("application/json".toMediaTypeOrNull()))
                .build()
            executeCancellable(httpClient.newCall(request)).use { response ->
                readBodyLimited(response.body, 16 * 1024)
                if (!response.isSuccessful) {
                    // Status only, never payload: a silent push failure
                    // here is exactly "app band = no notification".
                    Log.w(TAG, "Push backend rejected send: HTTP ${response.code}")
                }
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
                        f.name.startsWith("photo_") ||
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

    /**
     * Copies [uri] into cache with a hard size bound. Throws a typed,
     * user-readable error (too big / no space / unreadable) instead of
     * swallowing everything into null (audit B20).
     */
    private fun createTempFileFromUri(
        context: Context,
        uri: Uri,
        declaredSize: Long?
    ): File {
        val usable = try { context.cacheDir.usableSpace } catch (_: Exception) { 0L }
        if (declaredSize != null && usable in 1 until declaredSize) {
            throw IOException("Phone me jagah kam hai, kuch space khaali karo")
        }
        var file: File? = null
        try {
            val inputStream = context.contentResolver.openInputStream(uri)
                ?: throw IOException("File padh nahi paya")
            val tmp = File.createTempFile("upload_", ".tmp", context.cacheDir)
            file = tmp
            inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    // Bounded copy: abort (and clean up) past the size cap
                    // even if the provider lied about / omitted the size.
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
            return tmp
        } catch (e: IOException) {
            file?.delete()
            // Disk-full surfaces as a generic IOException from write().
            val msg = e.message.orEmpty()
            if (msg.contains("No space", ignoreCase = true)) {
                throw IOException("Phone me jagah kam hai, kuch space khaali karo")
            }
            throw e
        } catch (e: Exception) {
            file?.delete()
            throw IOException("File padh nahi paya")
        }
    }
}
