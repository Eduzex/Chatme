package com.example.ui.components

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

val ReactionEmojis = listOf("❤️", "😂", "😮", "😢", "🙏", "👍")

/** Long-press menu: react, reply, edit, delete, forward, download. No share link anywhere. */
@Composable
fun MessageActionsDialog(
    isMine: Boolean,
    isMedia: Boolean,
    canEdit: Boolean,
    onReact: (String) -> Unit,
    onReply: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onForward: () -> Unit,
    onDownload: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = GlassWhite,
        title = { Text("Message") },
        text = {
            Column {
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
                ActionRow("↩️  Reply") { onReply(); onDismiss() }
                if (canEdit) ActionRow("✏️  Edit") { onEdit(); onDismiss() }
                ActionRow("➡️  Forward") { onForward(); onDismiss() }
                if (isMedia) ActionRow("⬇️  Download to phone") { onDownload(); onDismiss() }
                if (isMine) ActionRow("🗑️  Delete for everyone") { onDelete(); onDismiss() }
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
    var text by remember { mutableStateOf(initialText) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = GlassWhite,
        title = { Text("Edit message") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (text.isNotBlank()) { onSave(text.trim()); onDismiss() } }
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
                LazyColumn {
                    items(targets, key = { it.first }) { (chatId, name) ->
                        Text(
                            text = name,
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
@Composable
fun ReactionsRow(reactions: Map<String, String>) {
    if (reactions.isEmpty()) return
    val grouped = reactions.values.groupingBy { it }.eachCount()
    Row(modifier = Modifier.padding(top = 2.dp)) {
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

/** Download media straight to the phone. The URL itself is never shown/shared. */
fun downloadMediaToPhone(context: Context, url: String, fileName: String) {
    if (url.isBlank()) {
        Toast.makeText(context, "Download not available", Toast.LENGTH_SHORT).show()
        return
    }
    // Storage Worker downloads need the Firebase token header.
    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
        try {
            val safeName = fileName.ifBlank { "chatme_${System.currentTimeMillis()}" }
            val downloadUrl = if (com.example.data.util.ChatMeCloudClient.isStorageUrl(url)) {
                url + if (url.contains("?")) "&download=1" else "?download=1"
            } else url
            val request = DownloadManager.Request(Uri.parse(downloadUrl))
                .setTitle(safeName)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safeName)
            if (com.example.data.util.ChatMeCloudClient.isStorageUrl(url)) {
                com.example.data.util.ChatMeCloudClient.getFirebaseToken()?.let { token ->
                    request.addRequestHeader("Authorization", "Bearer $token")
                }
            }
            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            manager.enqueue(request)
            Toast.makeText(context, "Downloading…", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(context, "Download failed", Toast.LENGTH_SHORT).show()
        }
    }
}
