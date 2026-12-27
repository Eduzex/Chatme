package com.example.ui.components

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.data.util.GiphyItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Location attach options: current location or live sharing. */
@Composable
fun LocationShareDialog(
    onPick: (liveMinutes: Long?) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        title = { Text("📍 Location bhejo") },
        text = {
            Column {
                LocationOption("📍  Current location") { onPick(null) }
                LocationOption("🔴  Live location • 15 minute") { onPick(15L) }
                LocationOption("🔴  Live location • 1 hour") { onPick(60L) }
                LocationOption("🔴  Live location • 8 hours") { onPick(480L) }
                Text(
                    "Live location tab tak update hogi jab tak ChatMe khula hai. " +
                        "Band karne ke liye bubble par Stop dabao.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun LocationOption(label: String, onClick: () -> Unit) {
    Text(
        text = label,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 12.dp)
    )
}

/** WhatsApp-style message info (delivered/seen state + sent time). */
@Composable
fun MessageInfoDialog(
    sentAtMs: Long?,
    delivered: Boolean,
    seen: Boolean,
    seenByCount: Int = -1,
    onDismiss: () -> Unit
) {
    val fmt = SimpleDateFormat("d MMM, h:mm a", Locale.getDefault())
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        title = { Text("ℹ️ Message info") },
        text = {
            Column {
                Text(
                    "🕐 Bheja: " + (sentAtMs?.let { fmt.format(Date(it)) }
                        ?: "bhej raha hai…"),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
                Text(
                    if (delivered || seen) "✓✓ Delivered" else "✓ Sent",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
                Text(
                    when {
                        seenByCount >= 0 -> "👁 Seen by $seenByCount"
                        seen -> "👁 Seen"
                        else -> "👁 Not seen yet"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

private val giphyHttp by lazy {
    OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
}

/**
 * Downloads a picked GIPHY GIF/sticker into cache so it can go through
 * the existing vault upload pipeline (only fileId stored, no GIPHY URL
 * ever shown in chat UI). Cap 25 MB like gallery GIFs.
 */
suspend fun downloadGiphyToCache(
    context: Context,
    item: GiphyItem
): Uri? = withContext(Dispatchers.IO) {
    try {
        val url = item.fullUrl.ifBlank { item.previewUrl }
        if (url.isBlank()) return@withContext null
        val request = Request.Builder().url(url).build()
        giphyHttp.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@withContext null
            val body = response.body ?: return@withContext null
            if (body.contentLength() > 25L * 1024L * 1024L) {
                return@withContext null
            }
            val dir = File(context.cacheDir, "giphy").apply { mkdirs() }
            val file = File(dir, "giphy_${item.id.hashCode()}.gif")
            body.byteStream().use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > 25L * 1024L * 1024L) {
                            file.delete()
                            return@withContext null
                        }
                        output.write(buffer, 0, read)
                    }
                }
            }
            if (file.length() == 0L) null else Uri.fromFile(file)
        }
    } catch (_: Exception) {
        null
    }
}
