package com.example.ui.components

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Content shared into ChatMe from another app (Instagram etc.). */
data class PendingShare(
    val text: String = "",
    val uris: List<Uri> = emptyList(),
    val mimeType: String = ""
)

data class ShareTarget(
    val id: String,
    val name: String,
    val avatar: String,
    val isGroup: Boolean
)

/** Pick a friend/group to send shared content to. */
@Composable
fun SharePickerDialog(
    share: PendingShare,
    targets: List<ShareTarget>,
    sending: Boolean,
    onPick: (ShareTarget) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!sending) onDismiss() },
        shape = RoundedCornerShape(24.dp),
        title = { Text("ChatMe par bhejo") },
        text = {
            Column {
                val preview = when {
                    share.uris.isNotEmpty() ->
                        "📎 ${share.uris.size} file" +
                            if (share.text.isNotBlank()) " • ${share.text}" else ""
                    else -> share.text
                }
                if (preview.isNotBlank()) {
                    Text(
                        preview,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = 10.dp)
                    )
                }
                if (sending) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.width(12.dp))
                        Text("Bhej raha hai…")
                    }
                } else if (targets.isEmpty()) {
                    Text("Pehle koi friend/group banao, phir share karo.")
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                        items(targets, key = { (if (it.isGroup) "g_" else "f_") + it.id }) { target ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onPick(target) }
                                    .padding(vertical = 8.dp)
                            ) {
                                UserAvatar(
                                    imageUrl = target.avatar,
                                    name = target.name,
                                    size = 44.dp
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text(
                                        target.name,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        if (target.isGroup) "Group" else "Friend",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme
                                            .onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, enabled = !sending) {
                Text("Cancel")
            }
        }
    )
}
