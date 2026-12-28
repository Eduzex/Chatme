package com.example.call

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import com.example.ui.theme.CreamBackground
import com.example.ui.theme.HoneyContainer
import com.example.ui.theme.HoneyOnContainer
import com.example.ui.theme.HoneyPrimary
import com.example.ui.theme.TealAccent
import com.example.ui.theme.WarmText
import com.example.ui.theme.WarmTextVariant
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

private val CallDarkBg = Color(0xFF1A120B)
private val CallDarkSurface = Color(0xFF2B2118)
private val DeclineRed = Color(0xFFE53935)

/**
 * Full-screen call UI (Cream Honey). Pure rendering of [state];
 * wire the callbacks to [CallManager] (toggleMute, toggleCamera,
 * flipCamera, toggleSpeaker, endCall, acceptCall, declineCall).
 * Show it whenever state.phase != IDLE. [onEnd] also acts as
 * "dismiss" on the ENDED/ERROR summary.
 */
@Composable
fun CallScreen(
    state: CallState,
    onToggleMute: () -> Unit,
    onToggleCamera: () -> Unit,
    onFlipCamera: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onEnd: () -> Unit,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    modifier: Modifier = Modifier
) {
    val showVideo = state.isVideo &&
        (state.phase == CallPhase.ACTIVE || state.phase == CallPhase.CONNECTING ||
            state.phase == CallPhase.OUTGOING_RINGING)
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(if (showVideo) CallDarkBg else CreamBackground)
    ) {
        when (state.phase) {
            CallPhase.INCOMING_RINGING -> IncomingCallUi(state, onAccept, onDecline)
            CallPhase.ENDED, CallPhase.DECLINED, CallPhase.MISSED, CallPhase.ERROR ->
                EndedCallUi(state, onEnd)
            CallPhase.IDLE -> Unit
            else -> ActiveCallUi(
                state = state,
                showVideo = showVideo,
                onToggleMute = onToggleMute,
                onToggleCamera = onToggleCamera,
                onFlipCamera = onFlipCamera,
                onToggleSpeaker = onToggleSpeaker,
                onEnd = onEnd
            )
        }
    }
}

// ----------------------------------------------------------------------
// Incoming
// ----------------------------------------------------------------------

@Composable
private fun IncomingCallUi(
    state: CallState,
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    val incoming = state.incoming
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(64.dp))
        Avatar(
            name = incoming?.callerName ?: "",
            imageUrl = incoming?.callerImage ?: "",
            size = 120
        )
        Spacer(Modifier.height(20.dp))
        Text(
            text = incoming?.callerName?.ifBlank { "ChatMe user" } ?: "ChatMe user",
            color = WarmText, fontSize = 26.sp, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = when {
                state.isGroup && state.isVideo -> "Incoming group video call"
                state.isGroup -> "Incoming group voice call"
                state.isVideo -> "Incoming video call"
                else -> "Incoming voice call"
            },
            color = WarmTextVariant, fontSize = 16.sp
        )
        if (state.isGroup) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Group calls support up to $MAX_CALL_PARTICIPANTS people",
                color = WarmTextVariant, fontSize = 13.sp
            )
        }
        Spacer(Modifier.weight(1f))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { onDecline() }) {
                RoundCallButton(
                    icon = Icons.Filled.CallEnd, description = "Decline",
                    background = DeclineRed, iconTint = Color.White, size = 72,
                    onClick = onDecline
                )
                Spacer(Modifier.height(8.dp))
                Text("Decline", color = WarmTextVariant, fontSize = 13.sp)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { onAccept() }) {
                RoundCallButton(
                    icon = if (state.isVideo) Icons.Filled.Videocam else Icons.Filled.Call,
                    description = "Accept",
                    background = TealAccent, iconTint = Color.White, size = 72,
                    onClick = onAccept
                )
                Spacer(Modifier.height(8.dp))
                Text("Accept", color = WarmTextVariant, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(48.dp))
    }
}

// ----------------------------------------------------------------------
// Active / ringing / connecting
// ----------------------------------------------------------------------

@Composable
private fun ActiveCallUi(
    state: CallState,
    showVideo: Boolean,
    onToggleMute: () -> Unit,
    onToggleCamera: () -> Unit,
    onFlipCamera: () -> Unit,
    onToggleSpeaker: () -> Unit,
    onEnd: () -> Unit
) {
    val remotes = state.participants.filter { !it.isSelf }
    Box(Modifier.fillMaxSize()) {
        if (showVideo) {
            RemoteVideoGrid(state, remotes)
        } else {
            VoiceCallBody(state, remotes)
        }

        // Header: status / timer
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 40.dp, start = 24.dp, end = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (!showVideo || remotes.none { it.videoTrack != null }) {
                // Names are already in the voice body / tiles.
            } else {
                Text(
                    text = remotes.joinToString(", ") { it.name.ifBlank { "ChatMe user" } },
                    color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = statusText(state),
                color = if (showVideo) Color.White.copy(alpha = 0.85f) else WarmTextVariant,
                fontSize = 15.sp
            )
            if (state.isGroup) {
                Text(
                    text = "Group call • up to $MAX_CALL_PARTICIPANTS people",
                    color = if (showVideo) Color.White.copy(alpha = 0.7f) else WarmTextVariant,
                    fontSize = 12.sp
                )
            }
            state.error?.let { notice ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = notice,
                    color = HoneyOnContainer, fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(HoneyContainer)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        // Local PiP
        if (showVideo && state.localVideoTrack != null && state.eglBaseContext != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 110.dp, end = 16.dp)
                    .size(width = 104.dp, height = 148.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .border(2.dp, HoneyPrimary, RoundedCornerShape(16.dp))
                    .background(CallDarkSurface)
            ) {
                if (state.cameraOn) {
                    VideoRenderer(
                        track = state.localVideoTrack,
                        eglContext = state.eglBaseContext,
                        mirror = state.isFrontCamera,
                        overlay = true,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Filled.VideocamOff, contentDescription = "Camera off",
                            tint = Color.White.copy(alpha = 0.7f)
                        )
                    }
                }
            }
        }

        // Controls
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 40.dp, start = 16.dp, end = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ControlButton(
                icon = if (state.muted) Icons.Filled.MicOff else Icons.Filled.Mic,
                description = if (state.muted) "Unmute" else "Mute",
                active = state.muted, dark = showVideo, onClick = onToggleMute
            )
            if (state.isVideo) {
                ControlButton(
                    icon = if (state.cameraOn) Icons.Filled.Videocam
                    else Icons.Filled.VideocamOff,
                    description = if (state.cameraOn) "Turn camera off" else "Turn camera on",
                    active = !state.cameraOn, dark = showVideo, onClick = onToggleCamera
                )
                ControlButton(
                    icon = Icons.Filled.Cameraswitch,
                    description = "Flip camera",
                    active = false, dark = showVideo, onClick = onFlipCamera
                )
            }
            ControlButton(
                icon = if (state.speakerOn) Icons.Filled.VolumeUp else Icons.Filled.Hearing,
                description = if (state.speakerOn) "Speaker on" else "Earpiece",
                active = state.speakerOn, dark = showVideo, onClick = onToggleSpeaker
            )
            RoundCallButton(
                icon = Icons.Filled.CallEnd, description = "End call",
                background = DeclineRed, iconTint = Color.White, size = 64,
                onClick = onEnd
            )
        }
    }
}

@Composable
private fun VoiceCallBody(state: CallState, remotes: List<CallParticipant>) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (remotes.size <= 1) {
            val peer = remotes.firstOrNull()
            Avatar(name = peer?.name ?: "", imageUrl = peer?.imageUrl ?: "", size = 128)
            Spacer(Modifier.height(20.dp))
            Text(
                text = peer?.name?.ifBlank { "ChatMe user" } ?: "ChatMe user",
                color = WarmText, fontSize = 26.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        } else {
            // Group voice: avatar tiles (self included).
            val everyone = state.participants
            everyone.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    row.forEach { p ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.width(120.dp)
                        ) {
                            Avatar(
                                name = p.name, imageUrl = p.imageUrl, size = 84,
                                dimmed = p.hasLeft || (!p.isConnected && !p.isSelf)
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = when {
                                    p.isSelf -> "You"
                                    p.hasLeft -> "${p.name.ifBlank { "ChatMe user" }} (left)"
                                    else -> p.name.ifBlank { "ChatMe user" }
                                },
                                color = WarmText, fontSize = 14.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = when {
                                    p.isSelf || p.isConnected -> "Connected"
                                    p.hasLeft -> "Left"
                                    else -> "Ringing…"
                                },
                                color = WarmTextVariant, fontSize = 12.sp
                            )
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }
}

@Composable
private fun RemoteVideoGrid(state: CallState, remotes: List<CallParticipant>) {
    val egl = state.eglBaseContext
    when {
        remotes.size <= 1 -> {
            val peer = remotes.firstOrNull()
            Box(Modifier.fillMaxSize().background(CallDarkBg)) {
                if (peer?.videoTrack != null && egl != null) {
                    key(peer.uid) {
                        VideoRenderer(
                            track = peer.videoTrack, eglContext = egl,
                            mirror = false, overlay = false,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Avatar(name = peer?.name ?: "", imageUrl = peer?.imageUrl ?: "", size = 112)
                        Spacer(Modifier.height(16.dp))
                        Text(
                            text = peer?.name?.ifBlank { "ChatMe user" } ?: "ChatMe user",
                            color = Color.White, fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
        else -> {
            // 2-3 remotes (+ self PiP) = up to 4 people total.
            Column(Modifier.fillMaxSize()) {
                remotes.chunked(2).forEach { row ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        row.forEach { peer ->
                            Box(
                                Modifier
                                    .weight(1f)
                                    .fillMaxSize()
                                    .background(CallDarkSurface)
                                    .border(1.dp, CallDarkBg)
                            ) {
                                if (peer.videoTrack != null && egl != null) {
                                    key(peer.uid) {
                                        VideoRenderer(
                                            track = peer.videoTrack, eglContext = egl,
                                            mirror = false, overlay = false,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                } else {
                                    Column(
                                        modifier = Modifier.fillMaxSize(),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Avatar(
                                            name = peer.name, imageUrl = peer.imageUrl,
                                            size = 72,
                                            dimmed = peer.hasLeft || !peer.isConnected
                                        )
                                    }
                                }
                                Text(
                                    text = when {
                                        peer.hasLeft -> "${peer.name.ifBlank { "ChatMe user" }} (left)"
                                        peer.isConnected -> peer.name.ifBlank { "ChatMe user" }
                                        else -> "${peer.name.ifBlank { "ChatMe user" }} • ringing…"
                                    },
                                    color = Color.White, fontSize = 13.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(10.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color.Black.copy(alpha = 0.45f))
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

// ----------------------------------------------------------------------
// Ended / error summary
// ----------------------------------------------------------------------

@Composable
private fun EndedCallUi(state: CallState, onEnd: () -> Unit) {
    val peer = state.participants.firstOrNull { !it.isSelf }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Avatar(name = peer?.name ?: "", imageUrl = peer?.imageUrl ?: "", size = 96)
        Spacer(Modifier.height(18.dp))
        Text(
            text = when (state.phase) {
                CallPhase.DECLINED -> "Call declined"
                CallPhase.MISSED -> "No answer"
                CallPhase.ERROR -> "Call failed"
                else -> "Call ended"
            },
            color = WarmText, fontSize = 24.sp, fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = state.error ?: if (state.durationSec > 0) {
                "Duration ${formatDuration(state.durationSec)}"
            } else {
                peer?.name?.ifBlank { "ChatMe user" } ?: ""
            },
            color = WarmTextVariant, fontSize = 15.sp,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(28.dp))
        Button(
            onClick = onEnd,
            colors = ButtonDefaults.buttonColors(
                containerColor = HoneyPrimary, contentColor = HoneyOnContainer
            ),
            shape = RoundedCornerShape(24.dp)
        ) {
            Text("Close", fontWeight = FontWeight.SemiBold)
        }
    }
}

// ----------------------------------------------------------------------
// Pieces
// ----------------------------------------------------------------------

@Composable
private fun Avatar(name: String, imageUrl: String, size: Int, dimmed: Boolean = false) {
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(if (dimmed) HoneyContainer.copy(alpha = 0.5f) else HoneyContainer),
        contentAlignment = Alignment.Center
    ) {
        if (imageUrl.isNotBlank()) {
            AsyncImage(
                model = imageUrl,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else if (name.isNotBlank()) {
            Text(
                text = name.trim().first().uppercase(),
                color = HoneyOnContainer,
                fontSize = (size / 2.4).sp,
                fontWeight = FontWeight.Bold
            )
        } else {
            Icon(
                Icons.Filled.Person, contentDescription = null,
                tint = HoneyOnContainer, modifier = Modifier.size((size / 2).dp)
            )
        }
    }
}

@Composable
private fun ControlButton(
    icon: ImageVector,
    description: String,
    active: Boolean,
    dark: Boolean,
    onClick: () -> Unit
) {
    val background = when {
        active -> HoneyPrimary
        dark -> Color.White.copy(alpha = 0.18f)
        else -> Color.White
    }
    val tint = when {
        active -> HoneyOnContainer
        dark -> Color.White
        else -> WarmText
    }
    RoundCallButton(
        icon = icon, description = description,
        background = background, iconTint = tint, size = 56, onClick = onClick
    )
}

@Composable
private fun RoundCallButton(
    icon: ImageVector,
    description: String,
    background: Color,
    iconTint: Color,
    size: Int,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(background)
    ) {
        Icon(
            icon, contentDescription = description, tint = iconTint,
            modifier = Modifier.size((size * 0.45f).dp)
        )
    }
}

/**
 * WebRTC video surface. The renderer is created once per composition
 * slot, the track sink is attached/detached with [track], and the
 * renderer is released on dispose. Callers key() by participant uid
 * so grid reshuffles don't mix surfaces up.
 */
@Composable
private fun VideoRenderer(
    track: VideoTrack,
    eglContext: EglBase.Context,
    mirror: Boolean,
    overlay: Boolean,
    modifier: Modifier = Modifier
) {
    val renderer = remember {
        SurfaceViewRendererHolder()
    }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            SurfaceViewRenderer(context).apply {
                init(eglContext, null)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                setEnableHardwareScaler(true)
                setMirror(mirror)
                if (overlay) setZOrderMediaOverlay(true)
                renderer.view = this
            }
        },
        update = { view ->
            view.setMirror(mirror)
            renderer.view = view
        }
    )
    DisposableEffect(track, renderer) {
        val view = renderer.view
        if (view != null) runCatching { track.addSink(view) }
        onDispose {
            if (view != null) runCatching { track.removeSink(view) }
        }
    }
    DisposableEffect(renderer) {
        onDispose {
            renderer.view?.let { runCatching { it.release() } }
            renderer.view = null
        }
    }
}

private class SurfaceViewRendererHolder {
    var view: SurfaceViewRenderer? = null
}

private fun statusText(state: CallState): String = when (state.phase) {
    CallPhase.OUTGOING_RINGING -> "Ringing…"
    CallPhase.CONNECTING -> "Connecting…"
    CallPhase.ACTIVE -> formatDuration(state.durationSec)
    CallPhase.INCOMING_RINGING -> "Incoming call"
    else -> ""
}

private fun formatDuration(totalSec: Long): String {
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
