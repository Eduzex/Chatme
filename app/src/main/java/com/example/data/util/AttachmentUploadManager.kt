package com.example.data.util

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class AttachmentUploadResult(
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
 * Handle for one in-flight upload running in the application scope.
 * Leaving the chat screen does not cancel it; only [cancel] does.
 */
class UploadHandle internal constructor(
    val id: String,
    private val deferred: Deferred<Result<AttachmentUploadResult>>,
    /** 0f..1f upload progress for UI state. */
    val progress: StateFlow<Float>
) {
    val isActive: Boolean get() = deferred.isActive
    val isCompleted: Boolean get() = deferred.isCompleted

    /** Waits for the result. Cancelling the *caller* does not cancel the upload. */
    suspend fun await(): Result<AttachmentUploadResult> = deferred.await()

    /** Explicitly cancels the upload (in-flight HTTP call is aborted). */
    fun cancel() {
        deferred.cancel()
    }
}

/**
 * Uploads run in an application-level scope, not the calling screen's
 * scope (audit B4): navigating away from a chat no longer kills an upload
 * mid-chunk. Callers that must act on completion after leaving the screen
 * should pass `onComplete`, which is invoked from the application scope
 * regardless of the caller's lifecycle — awaiting alone cannot deliver a
 * result to a screen that no longer exists.
 *
 * Token refresh / 401 retry and chunk streaming live in
 * [ChatMeCloudClient] (per-request token, one forced refresh on 401,
 * uploads serialised so chunk buffers never stack).
 */
object AttachmentUploadManager {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeHandles = ConcurrentHashMap<String, UploadHandle>()
    private val sweptTempFiles = AtomicBoolean(false)

    private val _activeProgress = MutableStateFlow<Map<String, Float>>(emptyMap())

    /** Live progress (0f..1f) per active upload id, for any UI to observe. */
    val activeProgress: StateFlow<Map<String, Float>> = _activeProgress.asStateFlow()

    /**
     * Starts an upload in the application scope and returns its handle
     * immediately. [onProgress] is called on a background thread;
     * [onComplete] is called once from the application scope with the
     * final result (success, failure, or cancellation as a failure).
     */
    fun startUpload(
        context: Context,
        uri: Uri,
        mediaCategory: String = "auto",
        chatId: String? = null,
        onProgress: ((Float) -> Unit)? = null,
        onComplete: ((Result<AttachmentUploadResult>) -> Unit)? = null
    ): UploadHandle {
        val appContext = context.applicationContext
        // Once per process: sweep stale temp files (audit B3 — the sweep
        // existed but had zero callers).
        if (sweptTempFiles.compareAndSet(false, true)) {
            try { ChatMeCloudClient.cleanupStaleTempFiles(appContext) } catch (_: Exception) {}
        }
        val id = UUID.randomUUID().toString()
        val progressFlow = MutableStateFlow(0f)
        _activeProgress.update { it + (id to 0f) }

        lateinit var handle: UploadHandle
        val deferred = appScope.async {
            try {
                val cloudResult = ChatMeCloudClient.uploadFile(
                    appContext, uri, mediaCategory, chatId = chatId,
                    onProgress = { fraction ->
                        val clamped = fraction.coerceIn(0f, 1f)
                        progressFlow.value = clamped
                        _activeProgress.update { it + (id to clamped) }
                        try { onProgress?.invoke(clamped) } catch (_: Exception) {}
                    }
                )
                val result = cloudResult.map { res ->
                    AttachmentUploadResult(
                        fileId = res.fileId,
                        fileName = res.fileName,
                        mimeType = res.mimeType,
                        fileSize = res.fileSize,
                        duration = res.duration,
                        fileUrl = res.fileUrl,
                        streamUrl = res.streamUrl,
                        downloadUrl = res.downloadUrl,
                        thumbnailUrl = res.thumbnailUrl
                    )
                }
                if (result.isSuccess) {
                    progressFlow.value = 1f
                    // Prepared-photo temp file has served its purpose; on
                    // failure it is kept so the caller can retry the same Uri.
                    deletePreparedPhotoTemp(appContext, uri)
                }
                result
            } catch (e: CancellationException) {
                // Explicit cancel(): keep structured cancellation for
                // await() callers; onComplete is notified by the watcher.
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                activeHandles.remove(id)
                _activeProgress.update { it - id }
            }
        }
        handle = UploadHandle(id, deferred, progressFlow.asStateFlow())
        activeHandles[id] = handle
        // A very fast failure may already have run the cleanup above.
        if (deferred.isCompleted) activeHandles.remove(id)
        if (onComplete != null) {
            // Completion delivery survives the caller leaving the screen.
            appScope.async {
                val result = try {
                    deferred.await()
                } catch (e: CancellationException) {
                    Result.failure(Exception("Upload cancel ho gaya"))
                } catch (e: Exception) {
                    Result.failure(e)
                }
                try { onComplete.invoke(result) } catch (_: Exception) {}
            }
        }
        return handle
    }

    /**
     * Uploads and suspends for the result. The upload itself runs in the
     * application scope: if the calling screen goes away, the upload still
     * finishes (pass [onComplete] to act on that result afterwards).
     */
    suspend fun uploadFile(
        context: Context,
        uri: Uri,
        mediaCategory: String = "auto",
        onProgress: ((Float) -> Unit)? = null,
        chatId: String? = null,
        onComplete: ((Result<AttachmentUploadResult>) -> Unit)? = null
    ): Result<AttachmentUploadResult> {
        val handle = startUpload(
            context, uri, mediaCategory,
            chatId = chatId, onProgress = onProgress, onComplete = onComplete
        )
        return try {
            handle.await()
        } catch (e: CancellationException) {
            // Caller cancelled (e.g. left the chat): the upload keeps
            // running in the application scope; only handle.cancel() or
            // cancelUpload(id) stops it.
            throw e
        }
    }

    /** Cancels one active upload by id. Returns false if not active. */
    fun cancelUpload(id: String): Boolean {
        val handle = activeHandles[id] ?: return false
        handle.cancel()
        return true
    }

    /** Cancels every active upload (e.g. on logout). */
    fun cancelAllUploads() {
        activeHandles.values.forEach { it.cancel() }
    }

    fun activeUploadCount(): Int = activeHandles.size

    private fun deletePreparedPhotoTemp(context: Context, uri: Uri) {
        try {
            if (uri.scheme != "file") return
            val path = uri.path ?: return
            val file = File(path)
            val cachePath = context.cacheDir.canonicalPath
            if (file.name.startsWith("photo_") &&
                file.canonicalPath.startsWith(cachePath)
            ) {
                file.delete()
            }
        } catch (_: Exception) {
        }
    }
}
