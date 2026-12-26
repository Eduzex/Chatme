package com.example.ui.components

import android.content.Context
import android.media.MediaPlayer
import android.media.PlaybackParams
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.data.model.Status
import com.example.data.model.User
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

// ---------------- Voice note bubble ----------------

@Composable
fun VoiceNoteBubble(audioUrl: String, durationSec: Long, isMine: Boolean) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val player = remember(audioUrl) { MediaPlayer() }
    var isPlaying by remember(audioUrl) { mutableStateOf(false) }
    var isPrepared by remember(audioUrl) { mutableStateOf(false) }
    var progress by remember(audioUrl) { mutableFloatStateOf(0f) }
    var speedIndex by remember(audioUrl) { mutableIntStateOf(0) }
    val speeds = listOf(1f, 1.5f, 2f)
    val speedLabels = listOf("1x", "1.5x", "2x")

    DisposableEffect(audioUrl) {
        onDispose {
            try { player.release() } catch (_: Exception) {}
        }
    }

    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            try {
                val dur = player.duration
                if (dur > 0) progress = player.currentPosition.toFloat() / dur.toFloat()
            } catch (_: Exception) {}
            delay(200)
        }
    }

    fun togglePlay() {
        try {
            if (isPlaying) {
                player.pause()
                isPlaying = false
            } else if (isPrepared) {
                player.playbackParams = PlaybackParams().setSpeed(speeds[speedIndex])
                player.start()
                isPlaying = true
            } else {
                player.reset()
                // Storage Worker audio needs the Firebase token header.
                scope.launch {
                    val headers = if (com.example.data.util.ChatMeCloudClient.isStorageUrl(audioUrl)) {
                        val token = com.example.data.util.ChatMeCloudClient.getFirebaseToken()
                        if (token != null) mapOf("Authorization" to "Bearer $token") else emptyMap()
                    } else emptyMap()
                    try {
                        player.setDataSource(context, android.net.Uri.parse(audioUrl), headers)
                        player.prepareAsync()
                    } catch (_: Exception) {
                        isPlaying = false
                    }
                }
                player.setOnPreparedListener { mp ->
                    isPrepared = true
                    mp.playbackParams = PlaybackParams().setSpeed(speeds[speedIndex])
                    mp.start()
                    isPlaying = true
                }
                player.setOnCompletionListener {
                    isPlaying = false
                    progress = 0f
                    try { it.seekTo(0) } catch (_: Exception) {}
                }
                player.setOnErrorListener { _, _, _ ->
                    isPlaying = false
                    true
                }
            }
        } catch (_: Exception) {
            isPlaying = false
        }
    }

    val bars = remember(audioUrl) {
        val seed = abs(audioUrl.hashCode())
        List(24) { i -> 6 + ((seed shr (i % 16)) + i * 7) % 18 }
    }
    val accent = if (isMine) Color(0xFFB97E00) else MaterialTheme.colorScheme.primary
    val shownSec = if (durationSec > 0) durationSec else 0L

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.width(230.dp)
    ) {
        Surface(
            shape = CircleShape,
            color = accent,
            modifier = Modifier
                .size(40.dp)
                .clickable { togglePlay() }
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = if (isPlaying) "Pause voice note" else "Play voice note",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.height(26.dp)
            ) {
                bars.forEachIndexed { i, h ->
                    val played = progress > 0f && i.toFloat() / bars.size <= progress
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height(h.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(
                                if (played) accent
                                else accent.copy(alpha = 0.35f)
                            )
                    )
                }
            }
            Text(
                text = "🎤 " + String.format("%d:%02d", shownSec / 60, shownSec % 60),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = accent.copy(alpha = 0.15f),
            modifier = Modifier.clickable {
                speedIndex = (speedIndex + 1) % speeds.size
                if (isPrepared) {
                    try {
                        val wasPlaying = isPlaying
                        player.playbackParams =
                            PlaybackParams().setSpeed(speeds[speedIndex])
                        if (!wasPlaying) player.pause()
                    } catch (_: Exception) {}
                }
            }
        ) {
            Text(
                text = speedLabels[speedIndex],
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = accent,
                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
            )
        }
    }
}

// ---------------- Sticker / GIF picker ----------------

private val STICKER_PACKS: List<Pair<String, List<String>>> = listOf(
    "😀 Faces" to listOf(
        "😀", "😂", "🤣", "😍", "🥰", "😘", "😎", "🤩", "🥳", "😜",
        "🤪", "😴", "🤔", "🙄", "😭", "😱", "🥺", "😤", "🤯", "🥴",
        "😇", "🤠", "🥸", "🤡", "👻", "💀", "🎃", "🤖", "👽", "💩"
    ),
    "❤️ Love" to listOf(
        "❤️", "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍", "💔", "❣️",
        "💕", "💞", "💓", "💗", "💖", "💘", "💝", "💟", "😻", "🫶"
    ),
    "🐶 Animals" to listOf(
        "🐶", "🐱", "🐭", "🐹", "🐰", "🦊", "🐻", "🐼", "🐨", "🐯",
        "🦁", "🐮", "🐷", "🐸", "🐵", "🐔", "🐧", "🦉", "🦄", "🐝"
    ),
    "🍔 Food" to listOf(
        "🍔", "🍕", "🍟", "🌮", "🍜", "🍩", "🍰", "🎂", "🍦", "🍫",
        "🍿", "☕", "🧋", "🍺", "🍎", "🍌", "🍇", "🍓", "🥑", "🌶️"
    ),
    "⚽ Fun" to listOf(
        "⚽", "🏏", "🎮", "🎧", "🎸", "🚀", "🔥", "⭐", "🌈", "🎉",
        "🎁", "🏆", "💯", "👍", "👏", "🙏", "💪", "✌️", "🤙", "🫡"
    )
)

private fun loadRecentStickers(context: Context): List<String> {
    val prefs = context.getSharedPreferences("chatme_stickers", Context.MODE_PRIVATE)
    return prefs.getString("recent", "").orEmpty()
        .split(",").filter { it.isNotBlank() }
}

private fun saveRecentSticker(context: Context, sticker: String) {
    val prefs = context.getSharedPreferences("chatme_stickers", Context.MODE_PRIVATE)
    val updated = (listOf(sticker) + loadRecentStickers(context))
        .distinct().take(24)
    prefs.edit().putString("recent", updated.joinToString(",")).apply()
}

/**
 * Built-in sticker packs + animated stickers. No API key / external service:
 * GIF tab sends a real .gif file from the gallery (rendered animated by Coil).
 */
@Composable
fun StickerGifPicker(
    onPickSticker: (sticker: String, animated: Boolean) -> Unit,
    onPickGifFile: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var tab by remember { mutableIntStateOf(0) } // 0 stickers, 1 animated, 2 gif
    var packIndex by remember { mutableIntStateOf(0) }
    val recent = remember { loadRecentStickers(context) }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(460.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Stickers & GIF",
                        style = MaterialTheme.typography.titleMedium
                            .copy(fontWeight = FontWeight.Bold),
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = tab == 0, onClick = { tab = 0 },
                        label = { Text("🎭 Stickers") }
                    )
                    FilterChip(
                        selected = tab == 1, onClick = { tab = 1 },
                        label = { Text("✨ Animated") }
                    )
                    FilterChip(
                        selected = tab == 2, onClick = { tab = 2 },
                        label = { Text("🎞 GIF") }
                    )
                }
                Spacer(Modifier.height(10.dp))

                if (tab == 2) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text("🎞", fontSize = 56.sp)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Apni gallery se GIF bhejo — chat me animated chalega.",
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(14.dp))
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clickable {
                                onDismiss()
                                onPickGifFile()
                            }
                        ) {
                            Text(
                                "Gallery se GIF chuno",
                                color = MaterialTheme.colorScheme.onPrimary,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)
                            )
                        }
                    }
                } else {
                    if (recent.isNotEmpty() && tab == 0) {
                        Text(
                            "Recent",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(recent) { sticker ->
                                Text(
                                    sticker, fontSize = 34.sp,
                                    modifier = Modifier
                                        .clickable {
                                            saveRecentSticker(context, sticker)
                                            onPickSticker(sticker, false)
                                            onDismiss()
                                        }
                                        .padding(4.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(STICKER_PACKS.indices.toList()) { i ->
                            FilterChip(
                                selected = packIndex == i,
                                onClick = { packIndex = i },
                                label = { Text(STICKER_PACKS[i].first) }
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(5),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(STICKER_PACKS[packIndex].second) { sticker ->
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(
                                        MaterialTheme.colorScheme.surfaceVariant
                                            .copy(alpha = 0.6f)
                                    )
                                    .clickable {
                                        saveRecentSticker(context, sticker)
                                        onPickSticker(sticker, tab == 1)
                                        onDismiss()
                                    }
                                    .padding(vertical = 10.dp)
                            ) {
                                if (tab == 1) {
                                    AnimatedStickerText(sticker, 36.sp)
                                } else {
                                    Text(sticker, fontSize = 36.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AnimatedStickerText(sticker: String, fontSize: androidx.compose.ui.unit.TextUnit) {
    val transition = rememberInfiniteTransition(label = "sticker")
    val scale by transition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(550),
            repeatMode = RepeatMode.Reverse
        ),
        label = "stickerScale"
    )
    Text(sticker, fontSize = fontSize, modifier = Modifier.scale(scale))
}

// ---------------- Status / Story ----------------

@Composable
fun StatusRingRow(
    statuses: List<Status>,
    currentUser: User,
    onAddStatus: () -> Unit,
    onOpenStatus: (Status) -> Unit
) {
    val latestByUser = remember(statuses) {
        statuses.groupBy { it.uid }.mapValues { it.value.first() }
            .values.sortedByDescending { it.createdAt }
    }
    Column(modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)) {
        Text(
            "Status",
            style = MaterialTheme.typography.labelLarge
                .copy(fontWeight = FontWeight.Bold),
            modifier = Modifier.padding(horizontal = 20.dp)
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            item {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clickable { onAddStatus() }
                ) {
                    Box(contentAlignment = Alignment.BottomEnd) {
                        UserAvatar(
                            imageUrl = currentUser.profileImage,
                            name = currentUser.fullName,
                            size = 56.dp
                        )
                        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary) {
                            Icon(
                                Icons.Default.Add, contentDescription = "Add status",
                                tint = Color.White, modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("My status", style = MaterialTheme.typography.labelSmall)
                }
            }
            items(latestByUser.filter { it.uid != currentUser.uid }) { status ->
                val seen = currentUser.uid in status.seenBy
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clickable { onOpenStatus(status) }
                ) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .border(
                                width = 2.5.dp,
                                color = if (seen) Color.LightGray
                                else MaterialTheme.colorScheme.primary,
                                shape = CircleShape
                            )
                            .padding(2.dp)
                    ) {
                        UserAvatar(
                            imageUrl = status.userAvatar,
                            name = status.userName,
                            size = 52.dp
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        status.userName.substringBefore(" "),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
fun StatusViewerDialog(status: Status, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(status.bgColor))
                .clickable { onDismiss() }
        ) {
            if (status.imageUrl.isNotBlank()) {
                AsyncImage(
                    model = status.imageUrl,
                    contentDescription = "Status photo",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }
            if (status.text.isNotBlank()) {
                Text(
                    status.text,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF2B2118),
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(32.dp)
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(18.dp)
            ) {
                UserAvatar(imageUrl = status.userAvatar, name = status.userName, size = 40.dp)
                Spacer(Modifier.width(10.dp))
                Text(
                    status.userName,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF2B2118)
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp)
            ) {
                Icon(Icons.Default.Close, contentDescription = "Close status")
            }
        }
    }
}

val STATUS_BG_COLORS = listOf(
    0xFFF2B705L, 0xFFFFE9A8L, 0xFF0E7C66L, 0xFFFF8A65L,
    0xFF7C4DFFL, 0xFF29B6F6L, 0xFFFF5A76L, 0xFF2B2118L
)

@Composable
fun StatusComposerDialog(
    onPostText: (text: String, bgColor: Long) -> Unit,
    onPickPhoto: () -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember { mutableStateOf("") }
    var bg by remember { mutableStateOf(STATUS_BG_COLORS[0]) }
    Dialog(onDismissRequest = onDismiss) {
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text(
                    "Add status (24 hours)",
                    style = MaterialTheme.typography.titleMedium
                        .copy(fontWeight = FontWeight.Bold)
                )
                Spacer(Modifier.height(12.dp))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(bg))
                ) {
                    Text(
                        text.ifBlank { "Kuch likho…" },
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (bg == 0xFF2B2118L) Color.White else Color(0xFF2B2118),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(16.dp)
                    )
                }
                Spacer(Modifier.height(10.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(STATUS_BG_COLORS) { color ->
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Color(color))
                                .border(
                                    width = if (bg == color) 3.dp else 1.dp,
                                    color = if (bg == color)
                                        MaterialTheme.colorScheme.primary
                                    else Color.LightGray,
                                    shape = CircleShape
                                )
                                .clickable { bg = color }
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { if (it.length <= 140) text = it },
                    placeholder = { Text("Status text…") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(14.dp))
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TextButton(onClick = { onDismiss(); onPickPhoto() }) {
                        Text("📷 Photo status")
                    }
                    Row {
                        TextButton(onClick = onDismiss) { Text("Cancel") }
                        TextButton(
                            enabled = text.isNotBlank(),
                            onClick = {
                                onPostText(text.trim(), bg)
                                onDismiss()
                            }
                        ) { Text("Post", fontWeight = FontWeight.Bold) }
                    }
                }
            }
        }
    }
}
