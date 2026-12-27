package com.example.ui.components

import android.content.Context
import android.widget.Toast
import android.media.MediaPlayer
import android.media.PlaybackParams
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.data.model.Status
import com.example.data.model.User
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID

// ---------------- Voice note bubble ----------------

/**
 * Ensures only one voice note plays at a time across all bubbles/chats.
 * The bubble that starts playback claims the slot; claiming stops whoever
 * held it before.
 */
private object VoicePlaybackCoordinator {
    var activeId: String? = null
        private set
    private var stopActive: (() -> Unit)? = null

    fun claim(id: String, stop: () -> Unit) {
        if (activeId != null && activeId != id) {
            try { stopActive?.invoke() } catch (_: Exception) {}
        }
        activeId = id
        stopActive = stop
    }

    fun release(id: String) {
        if (activeId == id) {
            activeId = null
            stopActive = null
        }
    }
}

@Composable
fun VoiceNoteBubble(
    audioUrl: String,
    durationSec: Long,
    isMine: Boolean,
    // View-once voice plays in-app only (it already does); FLAG_SECURE
    // is held while it plays. No download/share path exists here.
    viewOnce: Boolean = false
) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val player = remember(audioUrl) { MediaPlayer() }
    val bubbleId = remember(audioUrl) { UUID.randomUUID().toString() }
    var isPlaying by remember(audioUrl) { mutableStateOf(false) }
    var isPrepared by remember(audioUrl) { mutableStateOf(false) }
    var isLoading by remember(audioUrl) { mutableStateOf(false) }
    var progress by remember(audioUrl) { mutableFloatStateOf(0f) }
    var speedIndex by remember(audioUrl) { mutableIntStateOf(0) }
    var disposed by remember(audioUrl) { mutableStateOf(false) }
    var prepareJob by remember(audioUrl) { mutableStateOf<Job?>(null) }
    val speeds = listOf(1f, 1.5f, 2f)
    val speedLabels = listOf("1x", "1.5x", "2x")

    fun stopForOther() {
        // Also stop a still-preparing bubble, or it starts playing over
        // the bubble that just claimed playback.
        prepareJob?.cancel()
        prepareJob = null
        try { if (isPlaying || isLoading) player.pause() } catch (_: Exception) {}
        try { if (isLoading) player.reset() } catch (_: Exception) {}
        if (isLoading) {
            isLoading = false
            isPrepared = false
        }
        isPlaying = false
    }

    fun failPlayback() {
        isPlaying = false
        isPrepared = false
        isLoading = false
        progress = 0f
        try { player.reset() } catch (_: Exception) {}
        VoicePlaybackCoordinator.release(bubbleId)
        if (!disposed) {
            Toast.makeText(context, "Voice note play nahi hua", Toast.LENGTH_SHORT).show()
        }
    }

    DisposableEffect(audioUrl) {
        onDispose {
            disposed = true
            prepareJob?.cancel()
            VoicePlaybackCoordinator.release(bubbleId)
            try { player.release() } catch (_: Exception) {}
        }
    }

    // Prepare must not hang forever (dead network / expired token):
    // after 15s in loading, fail cleanly so the next tap retries.
    LaunchedEffect(isLoading) {
        if (isLoading) {
            delay(15_000)
            if (isLoading && !disposed) failPlayback()
        }
    }

    // FLAG_SECURE while a view-once voice note is playing.
    DisposableEffect(viewOnce, isPlaying) {
        val window = (context as? android.app.Activity)?.window
        val alreadySecure = window != null &&
            (window.attributes.flags and
                android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (viewOnce && isPlaying) {
            window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose {
            if (viewOnce && isPlaying && !alreadySecure) {
                window?.clearFlags(
                    android.view.WindowManager.LayoutParams.FLAG_SECURE
                )
            }
        }
    }

    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            try {
                val dur = player.duration
                if (dur > 0) {
                    progress = (player.currentPosition.toFloat() / dur.toFloat())
                        .coerceIn(0f, 1f)
                }
            } catch (_: Exception) {}
            delay(200)
        }
    }

    fun togglePlay() {
        // Ignore taps while preparing: a second tap used to reset() the
        // player mid-prepare and wedge the bubble.
        if (isLoading || disposed) return
        try {
            if (isPlaying) {
                player.pause()
                isPlaying = false
                VoicePlaybackCoordinator.release(bubbleId)
            } else if (isPrepared) {
                VoicePlaybackCoordinator.claim(bubbleId) { stopForOther() }
                // Speed is applied here (on resume), never while paused:
                // setPlaybackParams on a paused player can blip/start it.
                try {
                    player.playbackParams = PlaybackParams().setSpeed(speeds[speedIndex])
                } catch (_: Exception) {}
                player.start()
                isPlaying = true
            } else {
                if (audioUrl.isBlank()) {
                    Toast.makeText(context, "Voice note available nahi hai", Toast.LENGTH_SHORT)
                        .show()
                    return
                }
                VoicePlaybackCoordinator.claim(bubbleId) { stopForOther() }
                isLoading = true
                // Listeners first, before any async work, so no callback is missed.
                player.setOnPreparedListener { mp ->
                    if (disposed) return@setOnPreparedListener
                    isLoading = false
                    isPrepared = true
                    try {
                        mp.playbackParams = PlaybackParams().setSpeed(speeds[speedIndex])
                        mp.start()
                        isPlaying = true
                    } catch (_: Exception) {
                        failPlayback()
                    }
                }
                player.setOnCompletionListener {
                    isPlaying = false
                    progress = 0f
                    VoicePlaybackCoordinator.release(bubbleId)
                    try { it.seekTo(0) } catch (_: Exception) {}
                }
                player.setOnErrorListener { _, _, _ ->
                    // Full reset so the next tap retries from scratch instead
                    // of calling start() on a player stuck in error state.
                    failPlayback()
                    true
                }
                prepareJob = scope.launch {
                    try {
                        // Storage Worker audio needs the Firebase token header.
                        val headers =
                            if (com.example.data.util.ChatMeCloudClient.isStorageUrl(audioUrl)) {
                                val token =
                                    com.example.data.util.ChatMeCloudClient.getFirebaseToken()
                                if (token == null) {
                                    failPlayback()
                                    return@launch
                                }
                                mapOf("Authorization" to "Bearer $token")
                            } else emptyMap()
                        if (disposed) return@launch
                        player.reset()
                        player.setDataSource(context, android.net.Uri.parse(audioUrl), headers)
                        player.prepareAsync()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failPlayback()
                    }
                }
            }
        } catch (_: Exception) {
            failPlayback()
        }
    }

    val bars = remember(audioUrl) {
        // `and Int.MAX_VALUE`, not abs(): abs(Int.MIN_VALUE) stays negative.
        val seed = audioUrl.hashCode() and Int.MAX_VALUE
        List(24) { i -> (6 + ((seed shr (i % 16)) + i * 7) % 18).coerceIn(4, 24) }
    }
    val accent = if (isMine) Color(0xFFB97E00) else MaterialTheme.colorScheme.primary
    val shownSec = durationSec.coerceAtLeast(0L)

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
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = Color.White,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isPlaying) "Pause voice note" else "Play voice note",
                        tint = Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }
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
                text = "🎤 " + String.format(
                    Locale.US, "%d:%02d", shownSec / 60, shownSec % 60
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = accent.copy(alpha = 0.15f),
            modifier = Modifier.clickable {
                speedIndex = (speedIndex + 1) % speeds.size
                // Only touch the player while it is actually playing. While
                // paused/preparing the stored speed is applied on next start.
                if (isPlaying) {
                    try {
                        player.playbackParams =
                            PlaybackParams().setSpeed(speeds[speedIndex])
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
 * Built-in sticker packs + animated stickers.
 * GIF tab: when [onPickGiphy] is non-null it shows GIPHY search
 * ([GiphyPickerPanel], second arg = stickers mode) with the gallery
 * .gif option kept above it; when null (existing callers) it keeps the
 * gallery-only UI. Gallery GIFs render animated via Coil.
 */
@Composable
fun StickerGifPicker(
    onPickSticker: (sticker: String, animated: Boolean) -> Unit,
    onPickGifFile: () -> Unit,
    onDismiss: () -> Unit,
    onPickGiphy: ((com.example.data.util.GiphyItem, Boolean) -> Unit)? = null
) {
    val context = LocalContext.current
    var tab by remember { mutableIntStateOf(0) } // 0 stickers, 1 animated, 2 gif
    var packIndex by remember { mutableIntStateOf(0) }
    // One shared pulse for the whole animated grid instead of an infinite
    // transition per cell (30 animations = battery/jank).
    val stickerTransition = rememberInfiniteTransition(label = "stickerGrid")
    val stickerScale by stickerTransition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(550),
            repeatMode = RepeatMode.Reverse
        ),
        label = "stickerGridScale"
    )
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

                if (tab == 2 && onPickGiphy != null) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onDismiss()
                                    onPickGifFile()
                                }
                        ) {
                            Text(
                                "Gallery se GIF chuno",
                                color = MaterialTheme.colorScheme.onPrimary,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Box(modifier = Modifier.weight(1f)) {
                            GiphyPickerPanel(onPick = { item, stickers ->
                                onPickGiphy?.invoke(item, stickers)
                                onDismiss()
                            })
                        }
                    }
                } else if (tab == 2) {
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
                            items(recent, key = { it }) { sticker ->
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
                        items(STICKER_PACKS[packIndex.coerceIn(STICKER_PACKS.indices)].second) { sticker ->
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
                                    AnimatedStickerText(sticker, 36.sp, sharedScale = stickerScale)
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
fun AnimatedStickerText(
    sticker: String,
    fontSize: androidx.compose.ui.unit.TextUnit,
    sharedScale: Float? = null
) {
    if (sharedScale != null) {
        Text(sticker, fontSize = fontSize, modifier = Modifier.scale(sharedScale))
        return
    }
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

/** Expiry instant; statuses without expiresAt still die 24h after creation. */
private fun statusExpiryMs(status: Status): Long? {
    status.expiresAt?.let { return it.toDate().time }
    status.createdAt?.let { return it.toDate().time + 24L * 60 * 60 * 1000 }
    return null // just posted, server timestamp not resolved yet
}

private fun isStatusLive(status: Status, nowMs: Long): Boolean {
    val expiry = statusExpiryMs(status) ?: return true
    return expiry > nowMs
}

/** Readable text colour for a status background (luminance-based). */
private fun statusTextColor(bgColor: Long): Color {
    val r = ((bgColor shr 16) and 0xFF).toDouble()
    val g = ((bgColor shr 8) and 0xFF).toDouble()
    val b = (bgColor and 0xFF).toDouble()
    val luminance = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
    return if (luminance > 0.55) Color(0xFF2B2118) else Color.White
}

@Composable
fun StatusRingRow(
    statuses: List<Status>,
    currentUser: User,
    onAddStatus: () -> Unit,
    onOpenStatus: (Status) -> Unit
) {
    // Re-check expiry on a timer so a status does not stay visible past 24h
    // while the app sits open with no new snapshot.
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            nowMs = System.currentTimeMillis()
        }
    }
    val live = remember(statuses, nowMs) { statuses.filter { isStatusLive(it, nowMs) } }
    val latestByUser = remember(live) {
        live.groupBy { it.uid }
            .mapValues { (_, list) ->
                list.maxByOrNull { it.createdAt?.toDate()?.time ?: Long.MAX_VALUE }
            }
            .values.filterNotNull()
            .sortedByDescending { it.createdAt?.toDate()?.time ?: Long.MAX_VALUE }
    }
    val ownStatus = latestByUser.firstOrNull { it.uid == currentUser.uid }
    val ownCount = live.count { it.uid == currentUser.uid }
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
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(contentAlignment = Alignment.BottomEnd) {
                        // Own status is viewable: tapping the avatar opens it
                        // (with seen count); the + badge adds a new one.
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .then(
                                    if (ownStatus != null) {
                                        Modifier.border(
                                            width = 2.5.dp,
                                            color = MaterialTheme.colorScheme.primary,
                                            shape = CircleShape
                                        ).padding(2.dp)
                                    } else Modifier
                                )
                                .clickable {
                                    if (ownStatus != null) onOpenStatus(ownStatus)
                                    else onAddStatus()
                                }
                        ) {
                            UserAvatar(
                                imageUrl = currentUser.profileImage,
                                name = currentUser.fullName,
                                size = 56.dp
                            )
                        }
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clickable { onAddStatus() }
                        ) {
                            Icon(
                                Icons.Default.Add, contentDescription = "Add status",
                                tint = Color.White, modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (ownStatus != null) {
                            val seen = (ownStatus.seenBy.size - 1).coerceAtLeast(0)
                            "My status • 👁 $seen" +
                                if (ownCount > 1) " • $ownCount" else ""
                        } else "My status",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1
                    )
                }
            }
            items(
                latestByUser.filter { it.uid != currentUser.uid },
                key = { it.uid }
            ) { status ->
                // Seen only when EVERY live status of this user is seen:
                // checking just the newest (the one passed to onOpenStatus,
                // whose uid lets the caller gather all of them) greyed the
                // ring while older statuses were still unseen.
                val seen = live.filter { it.uid == status.uid }
                    .all { currentUser.uid in it.seenBy }
                val count = live.count { it.uid == status.uid }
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
                        status.userName.substringBefore(" ") +
                            if (count > 1) " • $count" else "",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/**
 * Single-status viewer (existing callers). Delegates to the list version,
 * so it also gets progress segments / 5s auto-dismiss.
 */
@Composable
fun StatusViewerDialog(
    status: Status,
    onDismiss: () -> Unit,
    currentUserId: String = ""
) {
    StatusViewerDialog(
        statuses = listOf(status),
        startIndex = 0,
        onDismiss = onDismiss,
        currentUserId = currentUserId
    )
}

/**
 * WhatsApp-style status sequence for ONE user: expired statuses are
 * filtered out, the rest play oldest-first ([startIndex] is an index into
 * that sorted, live list), each for 5s with a progress segment on top.
 * Tap right half = next, tap left half = previous, close button or
 * finishing the last status dismisses. [onStatusSeen] fires once per
 * status actually shown (including own statuses — caller may ignore
 * those). If nothing is live, dismisses immediately.
 */
@Composable
fun StatusViewerDialog(
    statuses: List<Status>,
    startIndex: Int = 0,
    onDismiss: () -> Unit,
    currentUserId: String = "",
    onStatusSeen: (Status) -> Unit = {}
) {
    val ordered = remember(statuses) {
        val nowMs = System.currentTimeMillis()
        statuses.filter { isStatusLive(it, nowMs) }
            .sortedBy { it.createdAt?.toDate()?.time ?: Long.MAX_VALUE }
    }
    if (ordered.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    // Keyed by owner uid so reusing the dialog for another user restarts
    // the sequence instead of keeping the previous user's position.
    var index by remember(ordered.first().uid) {
        mutableIntStateOf(startIndex.coerceIn(0, ordered.lastIndex))
    }
    val currentIndex = index.coerceIn(0, ordered.lastIndex)
    val status = ordered[currentIndex]

    fun goNext() {
        if (currentIndex < ordered.lastIndex) index = currentIndex + 1
        else onDismiss()
    }
    fun goPrevious() {
        if (currentIndex > 0) index = currentIndex - 1
    }

    // Report each shown status once per dialog session (going back and
    // forth does not re-fire).
    val reported = remember(ordered.first().uid) { mutableSetOf<Int>() }
    LaunchedEffect(currentIndex) {
        if (reported.add(currentIndex)) onStatusSeen(status)
    }

    // 5s per status; the segment fill and the auto-advance share one
    // animation, so they can never drift apart. Changing index (tap or
    // expiry) cancels and restarts it.
    val progress = remember { Animatable(0f) }
    LaunchedEffect(currentIndex) {
        progress.snapTo(0f)
        progress.animateTo(1f, tween(durationMillis = 5_000, easing = LinearEasing))
        goNext()
    }

    // Skip past a status the moment it expires instead of showing it dead.
    LaunchedEffect(currentIndex, status.expiresAt, status.createdAt) {
        val expiry = statusExpiryMs(status) ?: return@LaunchedEffect
        val remaining = expiry - System.currentTimeMillis()
        if (remaining <= 0) {
            goNext()
        } else {
            delay(remaining.coerceAtMost(24L * 60 * 60 * 1000))
            goNext()
        }
    }

    var statusImageLoading by remember(currentIndex) { mutableStateOf(true) }
    var statusImageFailed by remember(currentIndex) { mutableStateOf(false) }
    val hasImage = status.imageUrl.isNotBlank()
    // Over a photo, white text on a scrim; over a colour, luminance contrast.
    val textColor = if (hasImage) Color.White else statusTextColor(status.bgColor)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(status.bgColor))
        ) {
            if (hasImage) {
                AsyncImage(
                    model = status.imageUrl,
                    contentDescription = "Status photo",
                    contentScale = ContentScale.Fit,
                    onLoading = { statusImageLoading = true; statusImageFailed = false },
                    onSuccess = { statusImageLoading = false; statusImageFailed = false },
                    onError = { statusImageLoading = false; statusImageFailed = true },
                    modifier = Modifier.fillMaxSize()
                )
                if (statusImageLoading) {
                    CircularProgressIndicator(
                        color = Color.White,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
                if (statusImageFailed) {
                    Text(
                        "Status photo load nahi hui",
                        color = Color.White,
                        modifier = Modifier.align(Alignment.Center).padding(24.dp)
                    )
                }
            }
            if (status.text.isNotBlank()) {
                Text(
                    status.text,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    color = textColor,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(32.dp)
                        .then(
                            if (hasImage) {
                                Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color.Black.copy(alpha = 0.45f))
                                    .padding(horizontal = 18.dp, vertical = 12.dp)
                            } else Modifier
                        )
                )
            }
            // Tap zones, under the header/close button so those stay tappable.
            Row(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .semantics { contentDescription = "Previous status" }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { goPrevious() }
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .semantics { contentDescription = "Next status" }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { goNext() }
                )
            }
            // Progress segments: full = already shown, animated = current.
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                ordered.indices.forEach { i ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(textColor.copy(alpha = 0.35f))
                    ) {
                        val fraction = when {
                            i < currentIndex -> 1f
                            i == currentIndex -> progress.value
                            else -> 0f
                        }
                        if (fraction > 0f) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(fraction)
                                    .fillMaxHeight()
                                    .background(textColor)
                            )
                        }
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 18.dp, end = 18.dp, top = 30.dp, bottom = 18.dp)
                    .then(
                        if (hasImage) {
                            Modifier
                                .clip(RoundedCornerShape(24.dp))
                                .background(Color.Black.copy(alpha = 0.45f))
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        } else Modifier
                    )
            ) {
                UserAvatar(imageUrl = status.userAvatar, name = status.userName, size = 40.dp)
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(
                        status.userName,
                        fontWeight = FontWeight.Bold,
                        color = textColor
                    )
                    val timeText = status.createdAt?.let {
                        SimpleDateFormat("h:mm a", Locale.getDefault())
                            .format(it.toDate())
                    }.orEmpty()
                    val seenText = if (currentUserId.isNotBlank() &&
                        status.uid == currentUserId
                    ) {
                        "👁 ${(status.seenBy.size - 1).coerceAtLeast(0)} ne dekha"
                    } else ""
                    val sub = listOf(timeText, seenText)
                        .filter { it.isNotBlank() }.joinToString(" • ")
                    if (sub.isNotBlank()) {
                        Text(
                            sub,
                            style = MaterialTheme.typography.labelSmall,
                            color = textColor.copy(alpha = 0.85f)
                        )
                    }
                }
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 22.dp, end = 10.dp)
            ) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "Close status",
                    tint = textColor
                )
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
    var posting by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = { if (!posting) onDismiss() }) {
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
                        color = statusTextColor(bg),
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
                    supportingText = { Text("${text.length}/140") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(14.dp))
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TextButton(
                        enabled = !posting,
                        onClick = { posting = true; onDismiss(); onPickPhoto() }
                    ) {
                        Text("📷 Photo status")
                    }
                    Row {
                        TextButton(enabled = !posting, onClick = onDismiss) {
                            Text("Cancel")
                        }
                        TextButton(
                            enabled = text.isNotBlank() && !posting,
                            onClick = {
                                // Guard against double-tap duplicate statuses.
                                if (posting) return@TextButton
                                posting = true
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
