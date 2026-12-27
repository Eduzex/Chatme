package com.example.ui.components

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

val ReactionEmojis = listOf("❤️", "😂", "😮", "😢", "🙏", "👍")

/**
 * Long-press menu: react, reply, edit, delete, forward, download.
 * No share link anywhere.
 *
 * [viewOnce] messages never offer Forward/Download/Edit (that would bypass
 * view-once); [deleted]/[isSystem] messages offer no actions at all.
 * Callers should pass these from the message; they default to false so
 * existing call sites keep compiling.
 */
@Composable
fun MessageActionsDialog(
    isMine: Boolean,
    isMedia: Boolean,
    canEdit: Boolean,
    viewOnce: Boolean = false,
    deleted: Boolean = false,
    isSystem: Boolean = false,
    // Plain text for the Copy action; callers must pass "" for view-once.
    messageText: String = "",
    onReact: (String) -> Unit,
    onReply: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onForward: () -> Unit,
    onDownload: () -> Unit,
    onDismiss: () -> Unit,
    // v1.7 optional rows (null = hidden, old callers unchanged)
    starLabel: String? = null,
    onStar: (() -> Unit)? = null,
    pinLabel: String? = null,
    onPin: (() -> Unit)? = null,
    onInfo: (() -> Unit)? = null
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = GlassWhite,
        title = { Text("Message") },
        text = {
            Column {
                if (deleted || isSystem) {
                    Text(
                        if (deleted) "Ye message delete ho gaya hai" else "System message",
                        style = MaterialTheme.typography.bodyMedium
                    )
                } else {
                Row(modifier = Modifier.fillMaxWidth()) {
                    ReactionEmojis.forEach { emoji ->
                        Text(
                            text = emoji,
                            fontSize = 26.sp,
                            modifier = Modifier
                                .clickable { onReact(emoji); onDismiss() }
                                .padding(6.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                val clipboard = LocalClipboardManager.current
                ActionRow("↩️  Reply") { onReply(); onDismiss() }
                if (!viewOnce && messageText.isNotBlank()) {
                    ActionRow("📋  Copy") {
                        clipboard.setText(AnnotatedString(messageText))
                        onDismiss()
                    }
                }
                if (viewOnce) {
                    // Sender and receiver alike: view-once media cannot be
                    // forwarded, downloaded, saved or shared from here.
                    Text(
                        "👁 View-once — forward/download/save nahi hota",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 6.dp)
                    )
                }
                if (canEdit && !viewOnce) ActionRow("✏️  Edit") { onEdit(); onDismiss() }
                if (!viewOnce) ActionRow("➡️  Forward") { onForward(); onDismiss() }
                if (isMedia && !viewOnce) {
                    ActionRow("⬇️  Download to phone") { onDownload(); onDismiss() }
                }
                if (onStar != null && !viewOnce) {
                    ActionRow(starLabel ?: "⭐  Star") { onStar(); onDismiss() }
                }
                if (onPin != null && !viewOnce) {
                    ActionRow(pinLabel ?: "📌  Pin") { onPin(); onDismiss() }
                }
                if (onInfo != null) {
                    ActionRow("ℹ️  Message info") { onInfo(); onDismiss() }
                }
                if (isMine) ActionRow("🗑️  Delete for everyone") { onDelete(); onDismiss() }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun ActionRow(label: String, onClick: () -> Unit) {
    Text(
        text = label,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 10.dp)
    )
}

@Composable
fun EditMessageDialog(
    initialText: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember(initialText) { mutableStateOf(initialText) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = GlassWhite,
        title = { Text("Edit message") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { if (it.length <= 4000) text = it },
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                enabled = text.isNotBlank() && text.trim() != initialText.trim(),
                onClick = { onSave(text.trim()); onDismiss() }
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/** In-app forward target picker (chatId to display name). */
@Composable
fun ForwardPickerDialog(
    targets: List<Pair<String, String>>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = GlassWhite,
        title = { Text("Forward to…") },
        text = {
            if (targets.isEmpty()) {
                Text("No chats yet")
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 400.dp)) {
                    items(
                        targets.filter { it.first.isNotBlank() }.distinctBy { it.first },
                        key = { it.first }
                    ) { (chatId, name) ->
                        Text(
                            text = name.ifBlank { "Chat" },
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPick(chatId); onDismiss() }
                                .padding(vertical = 12.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/** Reaction chips shown under a bubble, e.g. ❤️ 2  😂 1 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReactionsRow(reactions: Map<String, String>) {
    if (reactions.isEmpty()) return
    val grouped = reactions.values.groupingBy { it }.eachCount()
    // FlowRow: many distinct reactions in a group wrap instead of overflowing.
    FlowRow(modifier = Modifier.padding(top = 2.dp)) {
        grouped.forEach { (emoji, count) ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = GlassWhite,
                modifier = Modifier.padding(end = 4.dp)
            ) {
                Text(
                    text = if (count > 1) "$emoji $count" else emoji,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
        }
    }
}

/**
 * Download media straight to the phone. The URL itself is never shown/shared.
 *
 * Storage files are downloaded through a short-lived signed URL, so neither
 * the raw Worker URL nor the Firebase token is handed to DownloadManager
 * (which persists request headers). If signing fails we abort with a Toast
 * instead of enqueueing an unauthenticated request that would 401 silently.
 */
fun downloadMediaToPhone(
    context: Context,
    url: String,
    fileName: String,
    mimeType: String = ""
) {
    val appContext = context.applicationContext
    if (url.isBlank()) {
        Toast.makeText(appContext, "Download not available", Toast.LENGTH_SHORT).show()
        return
    }
    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
        try {
            val downloadUrl: String =
                if (com.example.data.util.ChatMeCloudClient.isStorageUrl(url)) {
                    val fileId = com.example.data.util.ChatMeCloudClient.fileIdFromUrl(url)
                    val signed = fileId?.let {
                        com.example.data.util.ChatMeCloudClient.signedUrl(it)
                    }
                    if (signed.isNullOrBlank()) {
                        Toast.makeText(
                            appContext,
                            "Download nahi ho paya — net check karke dobara try karo",
                            Toast.LENGTH_SHORT
                        ).show()
                        return@launch
                    }
                    signed
                } else {
                    if (Uri.parse(url).scheme?.lowercase(Locale.US) != "https") {
                        Toast.makeText(
                            appContext, "Download not available", Toast.LENGTH_SHORT
                        ).show()
                        return@launch
                    }
                    url
                }

            val mime = mimeType.takeIf { it.contains("/") }
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                    fileName.substringAfterLast('.', "").lowercase(Locale.US)
                ).orEmpty()
            val safeName = sanitizeDownloadFileName(fileName, mime, url)

            val request = DownloadManager.Request(Uri.parse(downloadUrl))
                .setTitle(safeName)
                .setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
            if (mime.isNotBlank()) request.setMimeType(mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                request.setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS, safeName
                )
            } else {
                // Pre-Q public Downloads needs WRITE_EXTERNAL_STORAGE; the
                // app-specific dir needs no permission and always works.
                request.setDestinationInExternalFilesDir(
                    appContext, Environment.DIRECTORY_DOWNLOADS, safeName
                )
            }
            val manager =
                appContext.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            if (manager == null) {
                Toast.makeText(appContext, "Download failed", Toast.LENGTH_SHORT).show()
                return@launch
            }
            manager.enqueue(request)
            Toast.makeText(appContext, "Downloading…", Toast.LENGTH_SHORT).show()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Toast.makeText(appContext, "Download failed", Toast.LENGTH_SHORT).show()
        }
    }
}

/** Basename-only, safe-charset file name with an extension guaranteed. */
private fun sanitizeDownloadFileName(fileName: String, mimeType: String, url: String): String {
    var name = fileName.substringAfterLast('/').substringAfterLast('\\').trim()
    name = name.replace(Regex("[^A-Za-z0-9._\\- ]"), "_")
        .replace(Regex("\\.{2,}"), ".")
        .trim('.', ' ')
    if (name.isBlank()) name = "chatme_${System.currentTimeMillis()}"
    val hasExtension = name.substringAfterLast('.', "").let {
        it.isNotBlank() && it.length <= 10 && name.contains('.')
    }
    if (!hasExtension) {
        val ext = MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(mimeType.lowercase(Locale.US))
            ?: Uri.parse(url).path?.substringAfterLast('.', "")
                ?.lowercase(Locale.US)
                ?.takeIf { it.length in 2..5 && it.all { c -> c.isLetterOrDigit() } }
        if (!ext.isNullOrBlank()) name = "$name.$ext"
    }
    if (name.length > 120) {
        val ext = name.substringAfterLast('.', "")
        name = if (ext.isNotBlank() && ext.length <= 10) {
            name.take(120 - ext.length - 1) + "." + ext
        } else {
            name.take(120)
        }
    }
    return name
}
