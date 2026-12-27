package com.example.data.util

import android.content.Context
import android.net.Uri

@Deprecated("ImgBB is not used; uploads go through the hidden ChatMe storage Worker")
data class ImgBbResult(
    val url: String,
    val displayUrl: String,
    val thumbnailUrl: String
)

/**
 * Legacy name kept only so old call sites compile. There is NO ImgBB key and
 * NO ImgBB network call anywhere: this forwards to [AttachmentUploadManager]
 * (hidden ChatMe storage Worker, fileId only). Prefer AttachmentUploadManager.
 */
@Deprecated("Use AttachmentUploadManager; ImgBB is not used and no key exists")
object ImgBbUploader {

    suspend fun uploadImageUri(context: Context, uri: Uri): Result<ImgBbResult> {
        val result = AttachmentUploadManager.uploadFile(context, uri, "image")
        return result.map { res ->
            ImgBbResult(
                url = res.fileUrl,
                displayUrl = res.fileUrl,
                thumbnailUrl = res.thumbnailUrl
            )
        }
    }
}
