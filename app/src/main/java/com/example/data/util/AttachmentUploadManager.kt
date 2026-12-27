package com.example.data.util

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

object AttachmentUploadManager {

    suspend fun uploadFile(
        context: Context,
        uri: Uri,
        mediaCategory: String = "auto",
        onProgress: ((Float) -> Unit)? = null
    ): Result<AttachmentUploadResult> = withContext(Dispatchers.IO) {
        try {
            val cloudResult = ChatMeCloudClient.uploadFile(
                context, uri, mediaCategory, onProgress = onProgress
            )
            cloudResult.map { res ->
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
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
