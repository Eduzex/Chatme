package com.example.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.example.data.util.ChatMeCloudClient
import com.example.data.util.GiphyItem
import com.example.data.util.GiphyNotConfiguredException
import com.example.data.util.LinkPreview
import com.example.data.util.V17Clients
import com.example.ui.theme.CreamSurfaceVariant
import com.example.ui.theme.HoneyContainer
import com.example.ui.theme.HoneyPrimary
import com.example.ui.theme.HoneyPrimaryDark
import com.example.ui.theme.TealAccent
import com.example.ui.theme.TealContainer
import com.example.ui.theme.WarmText
import com.example.ui.theme.WarmTextVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * ChatMe v1.7 media components: inline video/audio players (Media3),
 * location bubble, link preview card and the GIPHY picker panel.
 *
 * Players are LAZY: no ExoPlayer (and no network fetch) exists until the
 * user taps play, so a chat full of video bubbles stays cheap. Callers pass
 * the message's raw fileUrl; on play these components resolve a storage
 * file to a short-lived signed URL first (the raw Worker /file/{id} URL
 * needs an Authorization header ExoPlayer does not send, so feeding it
 * directly 401s — v1.7 bug). Signed URLs are never shown in the UI.
 */

/**
 * Raw message URL -> playable URL: storage files via
 * [ChatMeCloudClient.signedUrl], other https URLs as-is, anything else
 * (blank / non-https / signing failed) null so the caller shows its
 * retry state instead of handing ExoPlayer a URL that will 401.
 */
private data class PlayableSource(val url: String, val authToken: String?)

/**
 * Storage media plays through the Worker /file route (Range +
 * Content-Type handled there) with the Firebase token attached ONLY
 * when the URL host is exactly STORAGE_HOST. The old path handed
 * ExoPlayer a vault signed URL directly, bypassing Worker Range/MIME
 * handling, which is why videos failed to play. Non-storage https
 * URLs play as-is and never receive the token.
 */
private suspend fun resolvePlayableUrl(rawUrl: String): PlayableSource? {
    if (rawUrl.isBlank()) return null
    return if (ChatMeCloudClient.isStorageUrl(rawUrl)) {
        val fileId = ChatMeCloudClient.fileIdFromUrl(rawUrl) ?: return null
        val token = ChatMeCloudClient.getFirebaseToken() ?: return null
        PlayableSource(ChatMeCloudClient.fileUrl(fileId), token)
    } else if (Uri.parse(rawUrl).scheme?.lowercase(Locale.US) == "https") {
        PlayableSource(rawUrl, null)
    } else {
        null
    }
}

private fun buildPlayer(context: Context, source: PlayableSource): ExoPlayer {
    val httpFactory = DefaultHttpDataSource.Factory()
        .setConnectTimeoutMs(15_000)
        .setReadTimeoutMs(30_000)
        .setAllowCrossProtocolRedirects(false)
    // Token only to STORAGE_HOST, checked again at build time.
    if (source.authToken != null && ChatMeCloudClient.isStorageUrl(source.url)) {
        httpFactory.setDefaultRequestProperties(
            mapOf("Authorization" to "Bearer ${source.authToken}")
        )
    }
    return ExoPlayer.Builder(context.applicationContext)
        .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
        .build().apply {
            setMediaItem(
                MediaItem.Builder().setUri(source.url)
                    .setMimeType(
                        when {
                            source.url.contains(".mp4", true) -> "video/mp4"
                            source.url.contains(".webm", true) -> "video/webm"
                            source.url.contains(".mp3", true) -> "audio/mpeg"
                            source.url.contains(".m4a", true) -> "audio/mp4"
                            else -> null
                        }
                    ).build()
            )
            prepare()
            playWhenReady = true
        }
}

// ---------------------------------------------------------------------------
// Inline video player
// ---------------------------------------------------------------------------

/**
 * 16:9 inline video bubble. Shows [thumbnailUrl] (or a honey placeholder)
 * with a play button; tapping creates the player and starts playback with
 * custom controls: play/pause, seek bar, mute toggle and a fullscreen
 * button that opens the same player in a full-screen dialog.
 */
@Composable
fun InlineVideoPlayer(
    videoUrl: String,
    thumbnailUrl: String? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var started by remember(videoUrl) { mutableStateOf(false) }
    var showFullscreen by remember(videoUrl) { mutableStateOf(false) }
    var muted by remember(videoUrl) { mutableStateOf(false) }
    var isPlaying by remember(videoUrl) { mutableStateOf(false) }
    var playbackState by remember(videoUrl) { mutableIntStateOf(Player.STATE_IDLE) }
    var positionMs by remember(videoUrl) { mutableLongStateOf(0L) }
    var durationMs by remember(videoUrl) { mutableLongStateOf(0L) }
    var errorText by remember(videoUrl) { mutableStateOf<String?>(null) }
    // v1.8: resolve a signed URL on play (raw storage URL 401s in
    // ExoPlayer). resolveTick re-runs resolution on retry, which also
    // refreshes an expired signed URL after a playback error.
    var resolvedUrl by remember(videoUrl) { mutableStateOf<PlayableSource?>(null) }
    var resolving by remember(videoUrl) { mutableStateOf(false) }
    var resolveTick by remember(videoUrl) { mutableIntStateOf(0) }

    LaunchedEffect(started, videoUrl, resolveTick) {
        if (!started || videoUrl.isBlank()) return@LaunchedEffect
        resolving = true
        try {
            val resolved = resolvePlayableUrl(videoUrl)
            if (resolved == null) {
                errorText = "Video play nahi ho raha, dobara try karo"
            } else {
                resolvedUrl = resolved
                errorText = null
            }
            resolving = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            errorText = "Video play nahi ho raha, dobara try karo"
            resolving = false
        }
    }

    val player = remember(resolvedUrl) {
        resolvedUrl?.let { buildPlayer(context, it) }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(state: Int) {
                playbackState = state
                if (state == Player.STATE_READY) errorText = null
            }

            override fun onPlayerError(error: PlaybackException) {
                errorText = "Video play nahi ho raha, dobara try karo"
                isPlaying = false
            }
        }
        player?.addListener(listener)
        onDispose {
            player?.removeListener(listener)
            player?.release()
        }
    }

    // Pause when the app/screen goes to background; never auto-resume.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, player) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) player?.pause()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(player, muted) {
        player?.volume = if (muted) 0f else 1f
    }

    LaunchedEffect(player) {
        while (player != null) {
            positionMs = player.currentPosition.coerceAtLeast(0L)
            val duration = player.duration
            durationMs = if (duration > 0) duration else 0L
            delay(400L)
        }
    }

    fun togglePlayPause() {
        if (errorText != null) {
            // Re-resolve: the signed URL may have expired (10 min TTL).
            errorText = null
            resolvedUrl = null
            resolveTick++
            return
        }
        val p = player ?: return
        when {
            p.playbackState == Player.STATE_ENDED -> {
                p.seekTo(0L)
                p.play()
            }
            p.isPlaying -> p.pause()
            else -> p.play()
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black)
    ) {
        when {
            videoUrl.isBlank() -> {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        Icons.Filled.Videocam,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.size(36.dp)
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Video available nahi hai",
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 13.sp
                    )
                }
            }

            player == null && started && errorText != null -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable { togglePlayPause() },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        Icons.Filled.Refresh,
                        contentDescription = "Retry",
                        tint = Color.White,
                        modifier = Modifier.size(30.dp)
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        errorText.orEmpty(),
                        color = Color.White,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
            }

            player == null && started -> {
                // Resolving the signed URL (or player about to exist).
                CircularProgressIndicator(
                    color = HoneyPrimary,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(36.dp)
                )
            }

            player == null -> {
                // Thumbnail / placeholder until the user taps play.
                if (!thumbnailUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = thumbnailUrl,
                        contentDescription = "Video",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(
                                Brush.linearGradient(
                                    listOf(HoneyContainer, TealContainer)
                                )
                            )
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.18f))
                        .clickable { started = true },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(HoneyPrimary),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Filled.PlayArrow,
                            contentDescription = "Play video",
                            tint = Color.White,
                            modifier = Modifier.size(32.dp)
                        )
                    }
                }
            }

            else -> {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            useController = false
                            setBackgroundColor(android.graphics.Color.BLACK)
                        }
                    },
                    update = { view ->
                        // While fullscreen owns the surface, detach inline.
                        view.player = if (showFullscreen) null else player
                    },
                    onRelease = { view -> view.player = null },
                    modifier = Modifier.fillMaxSize()
                )

                if (playbackState == Player.STATE_BUFFERING && errorText == null) {
                    CircularProgressIndicator(
                        color = HoneyPrimary,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(36.dp)
                    )
                }

                if (errorText != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.55f))
                            .clickable { togglePlayPause() },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = "Retry",
                            tint = Color.White,
                            modifier = Modifier.size(30.dp)
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            errorText.orEmpty(),
                            color = Color.White,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                    }
                } else {
                    VideoControls(
                        isPlaying = isPlaying,
                        positionMs = positionMs,
                        durationMs = durationMs,
                        muted = muted,
                        isFullscreen = false,
                        onPlayPause = { togglePlayPause() },
                        onSeek = { player.seekTo(it) },
                        onToggleMute = { muted = !muted },
                        onToggleFullscreen = { showFullscreen = true },
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                }
            }
        }
    }

    if (showFullscreen && player != null) {
        Dialog(
            onDismissRequest = { showFullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            useController = false
                            setBackgroundColor(android.graphics.Color.BLACK)
                        }
                    },
                    update = { view -> view.player = player },
                    onRelease = { view -> view.player = null },
                    modifier = Modifier.fillMaxSize()
                )
                IconButton(
                    onClick = { showFullscreen = false },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = "Close fullscreen",
                        tint = Color.White
                    )
                }
                VideoControls(
                    isPlaying = isPlaying,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    muted = muted,
                    isFullscreen = true,
                    onPlayPause = { togglePlayPause() },
                    onSeek = { player.seekTo(it) },
                    onToggleMute = { muted = !muted },
                    onToggleFullscreen = { showFullscreen = false },
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
        }
    }
}

@Composable
private fun VideoControls(
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    muted: Boolean,
    isFullscreen: Boolean,
    onPlayPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleMute: () -> Unit,
    onToggleFullscreen: () -> Unit,
    modifier: Modifier = Modifier
) {
    var scrubFraction by remember { mutableStateOf<Float?>(null) }
    val fraction = when {
        scrubFraction != null -> scrubFraction!!
        durationMs > 0 -> (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        else -> 0f
    }
    val shownPositionMs = if (scrubFraction != null && durationMs > 0) {
        (scrubFraction!! * durationMs).toLong()
    } else {
        positionMs
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f))
                )
            )
            .padding(horizontal = 4.dp)
    ) {
        Slider(
            value = fraction,
            onValueChange = { scrubFraction = it },
            onValueChangeFinished = {
                val target = scrubFraction
                scrubFraction = null
                if (target != null && durationMs > 0) {
                    onSeek((target * durationMs).toLong())
                }
            },
            enabled = durationMs > 0,
            colors = SliderDefaults.colors(
                thumbColor = HoneyPrimary,
                activeTrackColor = HoneyPrimary,
                inactiveTrackColor = Color.White.copy(alpha = 0.35f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            IconButton(onClick = onPlayPause) {
                Icon(
                    if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    tint = Color.White
                )
            }
            Text(
                "${formatMediaTime(shownPositionMs)} / ${formatMediaTime(durationMs)}",
                color = Color.White,
                fontSize = 12.sp
            )
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onToggleMute) {
                Icon(
                    if (muted) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                    contentDescription = if (muted) "Unmute" else "Mute",
                    tint = Color.White
                )
            }
            IconButton(onClick = onToggleFullscreen) {
                Icon(
                    if (isFullscreen) Icons.Filled.FullscreenExit
                    else Icons.Filled.Fullscreen,
                    contentDescription = if (isFullscreen) "Exit fullscreen" else "Fullscreen",
                    tint = Color.White
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Audio file player
// ---------------------------------------------------------------------------

/**
 * Compact audio-file bubble (mp3/m4a/...): play/pause, seek bar and
 * elapsed/total time. Player is created lazily on first play tap.
 */
@Composable
fun AudioFilePlayer(
    audioUrl: String,
    fileName: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var started by remember(audioUrl) { mutableStateOf(false) }
    var isPlaying by remember(audioUrl) { mutableStateOf(false) }
    var positionMs by remember(audioUrl) { mutableLongStateOf(0L) }
    var durationMs by remember(audioUrl) { mutableLongStateOf(0L) }
    var errorText by remember(audioUrl) { mutableStateOf<String?>(null) }
    var scrubFraction by remember(audioUrl) { mutableStateOf<Float?>(null) }
    // v1.8: signed-URL resolution, same as InlineVideoPlayer (raw
    // storage URL 401s in ExoPlayer).
    var resolvedUrl by remember(audioUrl) { mutableStateOf<PlayableSource?>(null) }
    var resolving by remember(audioUrl) { mutableStateOf(false) }
    var resolveTick by remember(audioUrl) { mutableIntStateOf(0) }

    LaunchedEffect(started, audioUrl, resolveTick) {
        if (!started || audioUrl.isBlank()) return@LaunchedEffect
        resolving = true
        try {
            val resolved = resolvePlayableUrl(audioUrl)
            if (resolved == null) {
                errorText = "Audio play nahi ho raha"
            } else {
                resolvedUrl = resolved
                errorText = null
            }
            resolving = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            errorText = "Audio play nahi ho raha"
            resolving = false
        }
    }

    val player = remember(resolvedUrl) {
        resolvedUrl?.let { buildPlayer(context, it) }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) errorText = null
                if (state == Player.STATE_ENDED) positionMs = durationMs
            }

            override fun onPlayerError(error: PlaybackException) {
                errorText = "Audio play nahi ho raha"
                isPlaying = false
            }
        }
        player?.addListener(listener)
        onDispose {
            player?.removeListener(listener)
            player?.release()
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, player) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) player?.pause()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(player) {
        while (player != null) {
            if (scrubFraction == null) {
                positionMs = player.currentPosition.coerceAtLeast(0L)
            }
            val duration = player.duration
            durationMs = if (duration > 0) duration else 0L
            delay(400L)
        }
    }

    val fraction = when {
        scrubFraction != null -> scrubFraction!!
        durationMs > 0 -> (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        else -> 0f
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(CreamSurfaceVariant)
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(if (audioUrl.isBlank()) WarmTextVariant else HoneyPrimary)
                .clickable(enabled = audioUrl.isNotBlank()) {
                    val p = player
                    when {
                        resolving -> Unit // signed URL abhi resolve ho raha hai
                        errorText != null -> {
                            // Re-resolve (expired signed URL / net retry).
                            errorText = null
                            resolvedUrl = null
                            started = true
                            resolveTick++
                        }
                        p == null -> started = true
                        p.playbackState == Player.STATE_ENDED -> {
                            p.seekTo(0L)
                            p.play()
                        }
                        p.isPlaying -> p.pause()
                        else -> p.play()
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (isPlaying) "Pause audio" else "Play audio",
                tint = Color.White,
                modifier = Modifier.size(24.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.MusicNote,
                    contentDescription = null,
                    tint = HoneyPrimaryDark,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    fileName.ifBlank { "Audio file" },
                    color = WarmText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Slider(
                value = fraction,
                onValueChange = { scrubFraction = it },
                onValueChangeFinished = {
                    val target = scrubFraction
                    scrubFraction = null
                    if (target != null && durationMs > 0) {
                        player?.seekTo((target * durationMs).toLong())
                    }
                },
                enabled = player != null && durationMs > 0,
                colors = SliderDefaults.colors(
                    thumbColor = HoneyPrimaryDark,
                    activeTrackColor = HoneyPrimaryDark,
                    inactiveTrackColor = HoneyContainer
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(24.dp)
            )
            Text(
                errorText
                    ?: if (resolving) "Load ho raha hai…"
                    else "${formatMediaTime(positionMs)} / ${formatMediaTime(durationMs)}",
                color = if (errorText != null) MaterialTheme.colorScheme.error
                else WarmTextVariant,
                fontSize = 11.sp
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Location bubble
// ---------------------------------------------------------------------------

/**
 * Map-style location card without any paid maps key: gradient "map" with
 * grid lines, a big pin, coordinates and an "Open in Maps" tap target
 * (geo: intent, https fallback). Live locations show a pulsing
 * "🔴 Live • till h:mm a" line until [liveUntilMs], then
 * "Live location ended". No raw API links are shown.
 */
@Composable
fun LocationBubble(
    lat: Double,
    lng: Double,
    liveUntilMs: Long? = null,
    isMine: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var nowMs by remember(liveUntilMs) { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(liveUntilMs) {
        while (liveUntilMs != null && System.currentTimeMillis() < liveUntilMs) {
            delay(15_000L)
            nowMs = System.currentTimeMillis()
        }
        nowMs = System.currentTimeMillis()
    }

    val isLive = liveUntilMs != null
    val liveActive = liveUntilMs != null && liveUntilMs > nowMs

    val transition = rememberInfiniteTransition(label = "livePulse")
    val pulseAlpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700),
            repeatMode = RepeatMode.Reverse
        ),
        label = "livePulseAlpha"
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(CreamSurfaceVariant)
            .clickable { openInMaps(context, lat, lng) }
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp)
                .background(
                    Brush.linearGradient(
                        if (isMine) listOf(HoneyContainer, TealContainer)
                        else listOf(TealContainer, HoneyContainer)
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            // Fake map grid + roads, purely decorative.
            Canvas(Modifier.fillMaxSize()) {
                val gridColor = Color.White.copy(alpha = 0.45f)
                val stepX = size.width / 5f
                val stepY = size.height / 4f
                for (i in 1..4) {
                    drawLine(
                        gridColor,
                        Offset(stepX * i, 0f),
                        Offset(stepX * i, size.height),
                        strokeWidth = 2f
                    )
                }
                for (i in 1..3) {
                    drawLine(
                        gridColor,
                        Offset(0f, stepY * i),
                        Offset(size.width, stepY * i),
                        strokeWidth = 2f
                    )
                }
                val roadColor = Color.White.copy(alpha = 0.8f)
                drawLine(
                    roadColor,
                    Offset(0f, size.height * 0.78f),
                    Offset(size.width, size.height * 0.30f),
                    strokeWidth = 10f
                )
                drawLine(
                    roadColor,
                    Offset(size.width * 0.22f, size.height),
                    Offset(size.width * 0.62f, 0f),
                    strokeWidth = 8f
                )
                drawCircle(
                    color = HoneyPrimary.copy(alpha = 0.30f),
                    radius = 44f,
                    center = center
                )
            }
            Text("📍", fontSize = 40.sp)
        }

        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            when {
                liveActive -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFE53935).copy(alpha = pulseAlpha))
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "🔴 Live • till ${formatClockTime(liveUntilMs!!)}",
                            color = Color(0xFFC62828),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                isLive -> Text(
                    "Live location ended",
                    color = WarmTextVariant,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                else -> Text(
                    "Location",
                    color = WarmText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                String.format(Locale.US, "%.5f, %.5f", lat, lng),
                color = WarmTextVariant,
                fontSize = 12.sp
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Open in Maps",
                    color = TealAccent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    Icons.Filled.OpenInNew,
                    contentDescription = null,
                    tint = TealAccent,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

private fun openInMaps(context: Context, lat: Double, lng: Double) {
    val latStr = String.format(Locale.US, "%.6f", lat)
    val lngStr = String.format(Locale.US, "%.6f", lng)
    val geoIntent = Intent(
        Intent.ACTION_VIEW,
        Uri.parse("geo:$latStr,$lngStr?q=$latStr,$lngStr(Location)")
    )
    try {
        context.startActivity(geoIntent)
        return
    } catch (_: Exception) {
        // No maps app handles geo: — fall through to the https link.
    }
    try {
        context.startActivity(
            Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://maps.google.com/?q=$latStr,$lngStr")
            )
        )
    } catch (_: Exception) {
        Toast.makeText(context, "Maps open nahi ho raha", Toast.LENGTH_SHORT).show()
    }
}

// ---------------------------------------------------------------------------
// Link preview card
// ---------------------------------------------------------------------------

/**
 * Link preview card: image on top (when present), title and description
 * capped at 2 lines each, small site name. Whole card taps through via
 * [onClick] (caller opens the URL).
 */
@Composable
fun LinkPreviewCard(
    preview: LinkPreview,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(CreamSurfaceVariant)
            .clickable { onClick() }
    ) {
        if (!preview.imageUrl.isNullOrBlank()) {
            AsyncImage(
                model = preview.imageUrl,
                contentDescription = preview.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
            )
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            if (!preview.siteName.isNullOrBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.Link,
                        contentDescription = null,
                        tint = TealAccent,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        preview.siteName.uppercase(Locale.US),
                        color = TealAccent,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(3.dp))
            }
            if (preview.title.isNotBlank()) {
                Text(
                    preview.title,
                    color = WarmText,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (preview.description.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    preview.description,
                    color = WarmTextVariant,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// GIPHY picker panel
// ---------------------------------------------------------------------------

/**
 * GIF/Sticker picker (~380dp tall): tabs, debounced search, trending on
 * open, animated preview grid. [onPick] receives the item and whether the
 * Stickers tab was active. When the Worker has no GIPHY key yet (503) a
 * clear setup-pending state is shown instead of a generic error.
 */
@Composable
fun GiphyPickerPanel(
    onPick: (item: GiphyItem, stickers: Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var stickersTab by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var giphyItems by remember { mutableStateOf<List<GiphyItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<Throwable?>(null) }
    var retryKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(stickersTab, query, retryKey) {
        loading = true
        error = null
        // Debounce typing; tab switches / trending load immediately.
        if (query.isNotBlank()) delay(450L)
        val result = if (query.isBlank()) {
            V17Clients.giphyTrending(stickersTab)
        } else {
            V17Clients.giphySearch(query, stickersTab)
        }
        result.fold(
            onSuccess = { loaded ->
                giphyItems = loaded
                error = null
            },
            onFailure = { failure ->
                giphyItems = emptyList()
                error = failure
            }
        )
        loading = false
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(380.dp)
            .background(CreamSurfaceVariant)
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        TabRow(
            selectedTabIndex = if (stickersTab) 1 else 0,
            containerColor = Color.Transparent,
            contentColor = HoneyPrimaryDark
        ) {
            Tab(
                selected = !stickersTab,
                onClick = { stickersTab = false },
                text = { Text("GIFs", fontWeight = FontWeight.SemiBold) }
            )
            Tab(
                selected = stickersTab,
                onClick = { stickersTab = true },
                text = { Text("Stickers", fontWeight = FontWeight.SemiBold) }
            )
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = {
                Text(if (stickersTab) "Search stickers" else "Search GIFs")
            },
            leadingIcon = {
                Icon(Icons.Filled.Search, contentDescription = null)
            },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Filled.Close, contentDescription = "Clear search")
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center
        ) {
            when {
                loading -> CircularProgressIndicator(color = HoneyPrimaryDark)

                error is GiphyNotConfiguredException -> Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 24.dp)
                ) {
                    Text("🎞️", fontSize = 34.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "GIF search setup pending — owner ko GIPHY key set karna hai",
                        color = WarmText,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Setup hote hi GIFs aur stickers yahin dikhenge.",
                        color = WarmTextVariant,
                        fontSize = 12.sp
                    )
                }

                error != null -> Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 24.dp)
                ) {
                    Text(
                        error?.message ?: "GIF load nahi hue",
                        color = WarmText,
                        fontSize = 14.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { retryKey++ }) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Retry")
                    }
                }

                giphyItems.isEmpty() -> Text(
                    if (query.isBlank()) "Abhi kuch trending nahi hai"
                    else "Kuch nahi mila, doosra word try karo",
                    color = WarmTextVariant,
                    fontSize = 13.sp
                )

                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(
                        giphyItems,
                        key = { item -> "${item.id}|${item.previewUrl}" }
                    ) { item ->
                        val ratio = if (item.width > 0 && item.height > 0) {
                            (item.width.toFloat() / item.height.toFloat())
                                .coerceIn(0.6f, 1.6f)
                        } else {
                            1f
                        }
                        AsyncImage(
                            model = item.previewUrl,
                            contentDescription = item.title.ifBlank { "GIF" },
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(ratio)
                                .clip(RoundedCornerShape(8.dp))
                                .background(HoneyContainer)
                                .clickable { onPick(item, stickersTab) }
                        )
                    }
                }
            }
        }

        Text(
            "Powered by GIPHY",
            color = WarmTextVariant,
            fontSize = 10.sp,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(top = 6.dp)
        )
    }
}

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

private fun formatMediaTime(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSeconds = ms / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, seconds)
    }
}

private fun formatClockTime(epochMs: Long): String =
    SimpleDateFormat("h:mm a", Locale.US).format(Date(epochMs))
