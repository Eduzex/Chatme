package com.example.call

import org.webrtc.EglBase
import org.webrtc.VideoTrack

/**
 * Batch D (v1.7) call models.
 *
 * Signaling schema (Firestore, rules are the coordinator's job):
 *
 *   calls/{callId}
 *     callId: String, callerId: String, callerName: String,
 *     callerImage: String, calleeIds: List<String>,
 *     groupId: String ("" for 1-to-1), chatId: String,
 *     isVideo: Boolean,
 *     status: "ringing" | "active" | "ended" | "declined" | "missed",
 *     createdAt: serverTimestamp, endedAt: serverTimestamp?,
 *     participants: List<String> (caller first, then callees; max 4)
 *
 *   calls/{callId}/signals/{signalId}
 *     fromUid: String, toUid: String,
 *     type: "offer" | "answer" | "ice" | "bye",
 *     sdp: String (offer/answer, "" otherwise),
 *     candidate: String (ice, "" otherwise),
 *     sdpMid: String, sdpMLineIndex: Long,
 *     createdAt: serverTimestamp
 *
 * Mesh: one PeerConnection per pair of participants. To avoid offer
 * glare the lexicographically smaller uid of each pair is always the
 * offerer; the other side waits for the offer signal. Signals are
 * stored documents, so an offer sent before the callee accepts is
 * replayed to them by the snapshot listener when they join.
 */

/** Hard cap for group mesh calls: caller + up to 3 others. */
const val MAX_CALL_PARTICIPANTS = 4

/** Outgoing/incoming ringing gives up after this long (-> missed). */
const val CALL_RING_TIMEOUT_MS = 45_000L

enum class CallPhase {
    IDLE,
    OUTGOING_RINGING,
    INCOMING_RINGING,
    CONNECTING,
    ACTIVE,
    ENDED,
    DECLINED,
    MISSED,
    ERROR
}

enum class CallOutcome {
    COMPLETED,   // connected, then someone hung up / left
    MISSED,      // ringing timed out with nobody connected
    DECLINED,    // callee declined (1-to-1)
    CANCELLED,   // caller hung up while still ringing
    FAILED       // permission / connection / signaling failure
}

/** One person in the call, for the UI grid. [videoTrack] is null for voice. */
data class CallParticipant(
    val uid: String,
    val name: String,
    val imageUrl: String = "",
    val isSelf: Boolean = false,
    val isConnected: Boolean = false,
    val hasLeft: Boolean = false,
    val videoTrack: VideoTrack? = null
)

/** A ringing call addressed to me, from [CallManager.observeIncomingCalls]. */
data class IncomingCall(
    val callId: String,
    val callerId: String,
    val callerName: String,
    val callerImage: String,
    val chatId: String,
    val groupId: String,
    val isVideo: Boolean,
    val calleeIds: List<String>,
    val participants: List<String>,
    val createdAtMillis: Long
) {
    val isGroup: Boolean get() = groupId.isNotEmpty()
}

/**
 * Emitted once per call on [CallManager.callLogEvents] (and the
 * [CallManager.onCallLog] callback) so the coordinator can post a
 * call-log chat message. Emitted on whichever side ends/observes the
 * end; the coordinator should de-duplicate (e.g. only the caller
 * posts) if both sides posting would double the log.
 */
data class CallLogEvent(
    val callId: String,
    val chatId: String,
    val groupId: String,
    val isVideo: Boolean,
    val isGroup: Boolean,
    val outcome: CallOutcome,
    val durationSec: Long,
    val peerIds: List<String>,
    val wasCaller: Boolean,
    val startedAtMillis: Long,
    val endedAtMillis: Long
)

/**
 * Everything [CallScreen] renders. [error] is fatal when [phase] is
 * [CallPhase.ERROR]; during a live call it may carry a non-fatal
 * notice (e.g. camera permission missing, joined voice-only).
 * [eglBaseContext] is needed by the video renderers; it is valid
 * only while a call session exists.
 */
data class CallState(
    val phase: CallPhase = CallPhase.IDLE,
    val callId: String = "",
    val chatId: String = "",
    val groupId: String = "",
    val isVideo: Boolean = false,
    val isGroup: Boolean = false,
    val participants: List<CallParticipant> = emptyList(),
    val localVideoTrack: VideoTrack? = null,
    val eglBaseContext: EglBase.Context? = null,
    val isFrontCamera: Boolean = true,
    val muted: Boolean = false,
    val cameraOn: Boolean = false,
    val speakerOn: Boolean = false,
    val durationSec: Long = 0L,
    val error: String? = null,
    val incoming: IncomingCall? = null
) {
    val isInCall: Boolean
        get() = phase == CallPhase.OUTGOING_RINGING ||
            phase == CallPhase.CONNECTING ||
            phase == CallPhase.ACTIVE
}
