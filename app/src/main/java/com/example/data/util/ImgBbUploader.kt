package com.example.data.util

import android.content.Context
import android.net.Uri

data class ImgBbResult(
    val url: String,
    val displayUrl: String,
    val thumbnailUrl: String
)

/**
 * Legacy wrapper redirected completely to ChatMe Cloud / Supabase Storage.
 * Zero Firebase Storage or ImgBB calls are made.
 */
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
