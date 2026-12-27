package com.example.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Locale


/**
 * Opens media in an external app WITHOUT ever handing out the raw storage
 * Worker URL: storage files are resolved to a short-lived signed URL first,
 * and if signing fails we stop with a Toast instead of falling back to the
 * authenticated URL (which would 401 externally and expose the endpoint).
 * Non-storage URLs must be https. Every startActivity is guarded.
 */
private fun openExternalMedia(
    context: Context,
    scope: CoroutineScope,
    url: String,
    mimeType: String,
    label: String
) {
    if (url.isBlank()) {
        Toast.makeText(context, "$label available nahi hai", Toast.LENGTH_SHORT).show()
        return
    }
    val appContext = context.applicationContext
    scope.launch {
        try {
            val playUrl: String = if (com.example.data.util.ChatMeCloudClient.isStorageUrl(url)) {
                val fileId = com.example.data.util.ChatMeCloudClient.fileIdFromUrl(url)
                val signed = fileId?.let {
                    com.example.data.util.ChatMeCloudClient.signedUrl(it)
                }
                if (signed.isNullOrBlank()) {
                    Toast.makeText(
                        appContext,
                        "$label khul nahi paya — net check karke dobara try karo",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }
                signed
            } else {
                val scheme = Uri.parse(url).scheme?.lowercase(Locale.US)
                if (scheme != "https") {
                    Toast.makeText(appContext, "$label khul nahi paya", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                url
            }
            val uri = Uri.parse(playUrl)
            val opened = try {
                appContext.startActivity(
                    Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mimeType.ifBlank { "*/*" })
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
                true
            } catch (_: Exception) {
                try {
                    appContext.startActivity(
                        Intent(Intent.ACTION_VIEW, uri)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    true
                } catch (_: Exception) {
                    false
                }
            }
            if (!opened) {
                Toast.makeText(
                    appContext,
                    "Is file ko kholne wala app phone me nahi hai",
                    Toast.LENGTH_SHORT
                ).show()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Toast.makeText(appContext, "$label khul nahi paya", Toast.LENGTH_SHORT).show()
        }
    }
}

private fun mimeForFileName(fileName: String, fallback: String): String {
    val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
    if (ext.isNotBlank()) {
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
    }
    return fallback
}

@Composable
fun VideoBubbleContent(
    videoUrl: String,
    thumbnailUrl: String,
    fileName: String,
    fileSize: Long,
    duration: Long,
    isMine: Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Never use the video file itself as the thumbnail model: Coil would
    // download the whole video trying to decode it as an image.
    val displayThumbnail = thumbnailUrl.takeIf { it.isNotBlank() && it != videoUrl }.orEmpty()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black.copy(alpha = 0.3f))
            .clickable {
                openExternalMedia(context, scope, videoUrl, "video/*", "Video")
            }
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(180.dp)
        ) {
            if (displayThumbnail.isNotBlank()) {
                AsyncImage(
                    model = displayThumbnail,
                    contentDescription = "Video thumbnail",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            
            // Play button overlay
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.6f),
                modifier = Modifier.align(Alignment.Center)
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = "Play Video",
                    tint = Color.White,
                    modifier = Modifier
                        .padding(12.dp)
                        .size(32.dp)
                )
            }

            // Video duration badge
            if (duration > 0) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color.Black.copy(alpha = 0.7f),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                ) {
                    Text(
                        text = formatDuration(duration),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Videocam,
                contentDescription = null,
                tint = if (isMine) Color.White else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = fileName.ifBlank { "Video" },
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = if (isMine) Color.White else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (fileSize > 0) {
                    Text(
                        text = formatFileSize(fileSize),
                        style = MaterialTheme.typography.labelSmall,
                        color = (if (isMine) Color.White else MaterialTheme.colorScheme.onSurfaceVariant).copy(alpha = 0.8f)
                    )
                }
            }
        }
    }
}

@Composable
fun AudioBubbleContent(
    audioUrl: String,
    fileName: String,
    fileSize: Long,
    duration: Long,
    isMine: Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isMine) Color.White.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                openExternalMedia(
                    context, scope, audioUrl,
                    mimeForFileName(fileName, "audio/*"), "Audio"
                )
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = if (isMine) Color.White else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = "Audio file",
                        tint = if (isMine) MaterialTheme.colorScheme.primary else Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = fileName.ifBlank { "Audio Voice Note" },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = if (isMine) Color.White else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (duration > 0) {
                        Text(
                            text = formatDuration(duration) + " • ",
                            style = MaterialTheme.typography.labelSmall,
                            color = (if (isMine) Color.White else MaterialTheme.colorScheme.onSurfaceVariant).copy(alpha = 0.8f)
                        )
                    }
                    Text(
                        text = formatFileSize(fileSize),
                        style = MaterialTheme.typography.labelSmall,
                        color = (if (isMine) Color.White else MaterialTheme.colorScheme.onSurfaceVariant).copy(alpha = 0.8f)
                    )
                }
            }
        }
    }
}

@Composable
fun DocumentBubbleContent(
    downloadUrl: String,
    fileName: String,
    fileSize: Long,
    mimeType: String,
    isMine: Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isMine) Color.White.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                val mime = mimeType.takeIf { it.contains("/") }
                    ?: mimeForFileName(fileName, "*/*")
                openExternalMedia(context, scope, downloadUrl, mime, "File")
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (isMine) Color.White else MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(42.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (mimeType.contains("pdf")) Icons.Default.Description else Icons.Default.InsertDriveFile,
                        contentDescription = "Document",
                        tint = if (isMine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = fileName.ifBlank { "Attachment File" },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = if (isMine) Color.White else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = formatFileSize(fileSize),
                    style = MaterialTheme.typography.labelSmall,
                    color = (if (isMine) Color.White else MaterialTheme.colorScheme.onSurfaceVariant).copy(alpha = 0.8f)
                )
            }

            Icon(
                imageVector = Icons.Default.Download,
                contentDescription = "Download",
                tint = if (isMine) Color.White else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

private fun formatDuration(seconds: Long): String {
    val safe = seconds.coerceAtLeast(0L)
    val mins = safe / 60
    val secs = safe % 60
    return String.format(Locale.US, "%d:%02d", mins, secs)
}

private fun formatFileSize(bytes: Long): String {
    if (bytes <= 0) return "File"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> String.format(Locale.US, "%.1f GB", gb)
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        kb >= 1.0 -> String.format(Locale.US, "%.1f KB", kb)
        else -> "$bytes B"
    }
}
