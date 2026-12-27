package com.example.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.data.util.LinkPreview
import com.example.data.util.V17Clients

/**
 * v1.7 message text rendering shared by direct + group bubbles:
 * location messages, call-log lines, and rich link previews.
 * Link preview metadata is fetched at render time via the worker
 * proxy and cached in memory only — it is NOT stored on the message
 * doc, so E2EE text stays encrypted at rest. (The URL itself is
 * sent to the worker to fetch the preview; see release notes.)
 */
@Composable
fun MessageTextWithPreview(text: String, textColor: Color) {
    val context = LocalContext.current
    val location = remember(text) {
        if (text.startsWith("📍")) V17Clients.parseLocationMessage(text) else null
    }
    if (location != null) {
        LocationBubble(
            lat = location.lat,
            lng = location.lng,
            liveUntilMs = location.liveUntilMs,
            isMine = false
        )
        return
    }
    Column {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            color = textColor
        )
        val url = remember(text) { V17Clients.extractFirstUrl(text) }
        if (url != null && !text.startsWith("📞")) {
            var preview by remember(url) { mutableStateOf<LinkPreview?>(null) }
            LaunchedEffect(url) {
                preview = V17Clients.fetchLinkPreview(url)
            }
            preview?.let { p ->
                Spacer(modifier = Modifier.height(6.dp))
                LinkPreviewCard(preview = p, onClick = {
                    try {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(p.url))
                        )
                    } catch (_: Exception) {
                        // No browser installed; ignore.
                    }
                })
            }
        }
    }
}
