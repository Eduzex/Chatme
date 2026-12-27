package com.example.call

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.R
import com.example.data.util.ChatMeCloudClient
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.util.UUID

/**
 * Batch D calls: 1-to-1 voice/video and group mesh (max
 * [MAX_CALL_PARTICIPANTS] people total), WebRTC media with Firestore
 * signaling (schema in CallModels.kt).
 *
 * Coordinator integration:
 *  - Collect [state]; show [CallScreen] whenever phase != IDLE.
 *  - Collect [observeIncomingCalls] while logged in; it also drives
 *    [state] into INCOMING_RINGING so CallScreen shows accept/decline.
 *  - Request RECORD_AUDIO (and CAMERA for video) before start/accept;
 *    missing permission lands in an ERROR state, never a crash.
 *  - Collect [callLogEvents] (or set [onCallLog]) to post the
 *    call-log chat message.
 *  - Handle FCM pushes with data type="call" (sent by [startCall])
 *    in the messaging service, ideally with a full-screen intent.
 *
 * Media: public STUN only, no TURN. Calls behind strict/symmetric
 * NAT may fail to connect; that surfaces as an ERROR state.
 */
object CallManager {

    private const val TAG = "ChatMeCall"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // ChatMe uses a NAMED Firestore database (not the default one);
    // signaling must live in the same database as chats/groups.
    @Volatile private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /**
     * Named database only (v1.8). The old fallback to the unnamed
     * default database silently split signaling from chats/groups
     * whenever init() had not run. Null context now fails safe:
     * callers no-op / surface their normal error state, with a log.
     */
    private val db: FirebaseFirestore?
        get() {
            val ctx = appContext
            if (ctx == null) {
                Log.w(TAG, "CallManager.init() not called; " +
                    "named Firestore unavailable, skipping")
                return null
            }
            return FirebaseFirestore.getInstance(
                ctx.getString(R.string.firestore_database_id)
            )
        }

    private val _state = MutableStateFlow(CallState())
    val state: StateFlow<CallState> = _state.asStateFlow()

    private val _callLogEvents = MutableSharedFlow<CallLogEvent>(extraBufferCapacity = 8)
    val callLogEvents: SharedFlow<CallLogEvent> = _callLogEvents.asSharedFlow()

    /** Optional callback mirror of [callLogEvents]. */
    var onCallLog: ((CallLogEvent) -> Unit)? = null

    @Volatile private var session: Session? = null
    @Volatile private var factoryReady = false
    private val busyDeclinedIds = mutableSetOf<String>()

    // ------------------------------------------------------------------
    // Session internals
    // ------------------------------------------------------------------

    private class Peer(
        val uid: String,
        val pc: PeerConnection,
        var remoteVideoTrack: VideoTrack? = null,
        var connected: Boolean = false,
        var remoteDescSet: Boolean = false,
        val pendingIce: MutableList<IceCandidate> = mutableListOf()
    )

    private class Session(
        val context: Context,
        val callId: String,
        val chatId: String,
        val groupId: String,
        val isVideo: Boolean,
        val myUid: String,
        val myName: String,
        val myImage: String,
        val wasCaller: Boolean,
        val peerIds: List<String>
    ) {
        val startedAtMillis: Long = System.currentTimeMillis()
        var activeSinceMillis: Long = 0L
        var logEmitted: Boolean = false
        var tornDown: Boolean = false

        var eglBase: EglBase? = null
        var factory: PeerConnectionFactory? = null
        var audioSource: AudioSource? = null
        var localAudioTrack: AudioTrack? = null
        var videoSource: VideoSource? = null
        var localVideoTrack: VideoTrack? = null
        var capturer: VideoCapturer? = null
        var surfaceHelper: SurfaceTextureHelper? = null
        var isFrontCamera: Boolean = true

        val peers = LinkedHashMap<String, Peer>()
        val processedSignalIds = mutableSetOf<String>()
        var callDocListener: ListenerRegistration? = null
        var signalsListener: ListenerRegistration? = null
        var ringTimeoutJob: Job? = null
        var timerJob: Job? = null
        val signalMutex = Mutex()
    }

    // ------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------

    /**
     * Starts an outgoing call. [calleeNames] is parallel to
     * [calleeIds] (may be shorter; missing names are fetched from
     * users/{uid}). Group calls are capped at [MAX_CALL_PARTICIPANTS]
     * people total including the caller; extra callees are dropped.
     * Returns the callId, or null if validation/permission/setup
     * failed (see [state] error).
     */
    suspend fun startCall(
        context: Context,
        chatId: String,
        groupId: String,
        calleeIds: List<String>,
        calleeNames: List<String>,
        isVideo: Boolean,
        myUid: String,
        myName: String,
        myImage: String
    ): String? {
        if (session != null || _state.value.isInCall) {
            setError("Already in a call")
            return null
        }
        val callees = calleeIds.distinct().filter { it.isNotBlank() && it != myUid }
            .take(MAX_CALL_PARTICIPANTS - 1)
        if (callees.isEmpty()) {
            setError("Nobody to call")
            return null
        }
        if (!hasPermission(context, Manifest.permission.RECORD_AUDIO)) {
            setError("Microphone permission is needed for calls")
            return null
        }

        init(context)
        val callId = UUID.randomUUID().toString()
        val s = Session(
            context.applicationContext, callId, chatId, groupId, isVideo,
            myUid, myName, myImage, wasCaller = true, peerIds = callees
        )
        session = s
        val names = callees.mapIndexed { i, uid -> uid to (calleeNames.getOrNull(i) ?: "") }.toMap()
        publishParticipants(s, names, emptyMap())
        _state.value = _state.value.copy(
            phase = CallPhase.OUTGOING_RINGING,
            callId = callId, chatId = chatId, groupId = groupId,
            isVideo = isVideo, isGroup = groupId.isNotEmpty(),
            incoming = null, error = null, durationSec = 0L,
            muted = false, speakerOn = isVideo
        )

        return try {
            setupMedia(s)
            val doc = hashMapOf<String, Any?>(
                "callId" to callId,
                "callerId" to myUid,
                "callerName" to myName,
                "callerImage" to myImage,
                "calleeIds" to callees,
                "groupId" to groupId,
                "chatId" to chatId,
                "isVideo" to isVideo,
                "status" to "ringing",
                "createdAt" to FieldValue.serverTimestamp(),
                "endedAt" to null,
                "participants" to (listOf(myUid) + callees)
            )
            val firestore = db
                ?: throw IllegalStateException("Calls abhi ready nahi hain")
            firestore.collection("calls").document(callId).set(doc).await()
            joinMesh(s)
            listenToCall(s)
            startRingTimeout(s)
            scope.launch {
                runCatching {
                    ChatMeCloudClient.sendPushNotification(
                        targetUserIds = callees,
                        title = myName.ifBlank { "ChatMe" },
                        body = when {
                            groupId.isNotEmpty() && isVideo -> "Incoming group video call"
                            groupId.isNotEmpty() -> "Incoming group voice call"
                            isVideo -> "Incoming video call"
                            else -> "Incoming voice call"
                        },
                        data = mapOf(
                            "type" to "call",
                            "callId" to callId,
                            "isVideo" to isVideo.toString(),
                            "senderName" to myName,
                            "senderImage" to myImage,
                            "callerId" to myUid,
                            "chatId" to chatId,
                            "groupId" to groupId,
                            "channelId" to "channel_calls"
                        )
                    )
                }.onFailure { Log.w(TAG, "call push failed", it) }
            }
            callId
        } catch (e: Exception) {
            Log.w(TAG, "startCall failed", e)
            teardown(s, CallOutcome.FAILED, updateStatus = "ended",
                error = "Could not start the call. Check your connection and try again.")
            null
        }
    }

    /**
     * Emits the newest ringing call addressed to [myUid] (stale calls
     * older than the ring timeout are ignored). While collected, it
     * also moves [state] to INCOMING_RINGING when idle, clears it
     * (with a MISSED log event) when the caller gives up, and
     * auto-declines new 1-to-1 calls while already in a call.
     * Collect once, while logged in.
     */
    fun observeIncomingCalls(myUid: String): Flow<IncomingCall> = callbackFlow {
        var lastEmittedId: String? = null
        val firestore = db
        if (firestore == null) {
            // Not initialised: emit nothing, stay open until cancelled.
            awaitClose { }
            return@callbackFlow
        }
        val registration = firestore.collection("calls")
            .whereArrayContains("calleeIds", myUid)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "incoming calls listener error", error)
                    return@addSnapshotListener
                }
                val now = System.currentTimeMillis()
                val ringing = snapshot?.documents.orEmpty().mapNotNull { doc ->
                    if (doc.getString("status") != "ringing") return@mapNotNull null
                    val created = doc.getTimestamp("createdAt")?.toDate()?.time ?: now
                    if (now - created > CALL_RING_TIMEOUT_MS + 15_000L) return@mapNotNull null
                    IncomingCall(
                        callId = doc.getString("callId") ?: doc.id,
                        callerId = doc.getString("callerId") ?: "",
                        callerName = doc.getString("callerName") ?: "",
                        callerImage = doc.getString("callerImage") ?: "",
                        chatId = doc.getString("chatId") ?: "",
                        groupId = doc.getString("groupId") ?: "",
                        isVideo = doc.getBoolean("isVideo") ?: false,
                        calleeIds = stringList(doc.get("calleeIds")),
                        participants = stringList(doc.get("participants")),
                        createdAtMillis = created
                    )
                }.filter { it.callerId.isNotBlank() && it.callerId != myUid }
                    .maxByOrNull { it.createdAtMillis }

                val current = _state.value
                when {
                    ringing == null -> {
                        // The call we were showing stopped ringing
                        // (caller hung up / timed out) before we answered.
                        if (current.phase == CallPhase.INCOMING_RINGING &&
                            current.incoming != null && session == null
                        ) {
                            val missed = current.incoming
                            _state.value = CallState(phase = CallPhase.MISSED)
                            emitLog(
                                CallLogEvent(
                                    callId = missed.callId, chatId = missed.chatId,
                                    groupId = missed.groupId, isVideo = missed.isVideo,
                                    isGroup = missed.isGroup, outcome = CallOutcome.MISSED,
                                    durationSec = 0L, peerIds = listOf(missed.callerId),
                                    wasCaller = false,
                                    startedAtMillis = missed.createdAtMillis,
                                    endedAtMillis = System.currentTimeMillis()
                                )
                            )
                            scheduleResetToIdle()
                        }
                        lastEmittedId = null
                    }
                    current.isInCall && ringing.callId != current.callId -> {
                        // Busy: decline 1-to-1, ignore group invites.
                        if (!ringing.isGroup && busyDeclinedIds.add(ringing.callId)) {
                            declineCall(ringing.callId, myUid)
                        }
                    }
                    current.phase == CallPhase.INCOMING_RINGING &&
                        current.incoming?.callId == ringing.callId -> Unit // already showing
                    session == null -> {
                        _state.value = CallState(
                            phase = CallPhase.INCOMING_RINGING,
                            callId = ringing.callId, chatId = ringing.chatId,
                            groupId = ringing.groupId, isVideo = ringing.isVideo,
                            isGroup = ringing.isGroup, incoming = ringing,
                            speakerOn = ringing.isVideo,
                            participants = listOf(
                                CallParticipant(
                                    uid = ringing.callerId,
                                    name = ringing.callerName,
                                    imageUrl = ringing.callerImage
                                )
                            )
                        )
                        if (lastEmittedId != ringing.callId) {
                            lastEmittedId = ringing.callId
                            trySend(ringing)
                        }
                    }
                }
            }
        awaitClose { registration.remove() }
    }

    /**
     * Accepts [incoming]. Returns false (with an ERROR state) if
     * permission/setup failed or another call is already running.
     */
    suspend fun acceptCall(
        context: Context,
        incoming: IncomingCall,
        myUid: String,
        myName: String,
        myImage: String
    ): Boolean {
        init(context)
        if (session != null) return false
        if (!hasPermission(context, Manifest.permission.RECORD_AUDIO)) {
            setError("Microphone permission is needed for calls")
            return false
        }
        val peerIds = (incoming.participants.ifEmpty {
            listOf(incoming.callerId) + incoming.calleeIds
        }).distinct().filter { it.isNotBlank() && it != myUid }
            .take(MAX_CALL_PARTICIPANTS - 1)
        if (peerIds.isEmpty()) {
            setError("This call is no longer available")
            return false
        }
        val s = Session(
            context.applicationContext, incoming.callId, incoming.chatId,
            incoming.groupId, incoming.isVideo, myUid, myName, myImage,
            wasCaller = false, peerIds = peerIds
        )
        session = s
        publishParticipants(
            s,
            mapOf(incoming.callerId to incoming.callerName),
            mapOf(incoming.callerId to incoming.callerImage)
        )
        _state.value = _state.value.copy(
            phase = CallPhase.CONNECTING,
            callId = incoming.callId, chatId = incoming.chatId,
            groupId = incoming.groupId, isVideo = incoming.isVideo,
            isGroup = incoming.isGroup, incoming = null, error = null,
            durationSec = 0L, muted = false, speakerOn = incoming.isVideo
        )
        return try {
            setupMedia(s)
            runCatching {
                db?.collection("calls")?.document(incoming.callId)
                    ?.update("status", "active")?.await()
            }
            joinMesh(s)
            listenToCall(s)
            startRingTimeout(s)
            true
        } catch (e: Exception) {
            Log.w(TAG, "acceptCall failed", e)
            teardown(s, CallOutcome.FAILED, updateStatus = null,
                error = "Could not join the call. Check your connection and try again.")
            false
        }
    }

    /** Accept by id (e.g. from a push tap); fetches the call doc first. */
    suspend fun acceptCall(
        context: Context,
        callId: String,
        myUid: String,
        myName: String,
        myImage: String
    ): Boolean {
        init(context)
        val doc = runCatching {
            db?.collection("calls")?.document(callId)?.get()?.await()
        }.getOrNull()
        if (doc == null || !doc.exists()) {
            setError("This call is no longer available")
            return false
        }
        val incoming = IncomingCall(
            callId = doc.getString("callId") ?: doc.id,
            callerId = doc.getString("callerId") ?: "",
            callerName = doc.getString("callerName") ?: "",
            callerImage = doc.getString("callerImage") ?: "",
            chatId = doc.getString("chatId") ?: "",
            groupId = doc.getString("groupId") ?: "",
            isVideo = doc.getBoolean("isVideo") ?: false,
            calleeIds = stringList(doc.get("calleeIds")),
            participants = stringList(doc.get("participants")),
            createdAtMillis = doc.getTimestamp("createdAt")?.toDate()?.time
                ?: System.currentTimeMillis()
        )
        return acceptCall(context, incoming, myUid, myName, myImage)
    }

    /**
     * Declines a ringing call. 1-to-1: marks the call declined.
     * Group: only signals "bye" to the participants, the call
     * continues for everyone else. Fire-and-forget.
     */
    fun declineCall(callId: String, myUid: String) {
        if (_state.value.phase == CallPhase.INCOMING_RINGING &&
            _state.value.incoming?.callId == callId && session == null
        ) {
            val incoming = _state.value.incoming
            _state.value = CallState(phase = CallPhase.DECLINED)
            if (incoming != null) {
                emitLog(
                    CallLogEvent(
                        callId = incoming.callId, chatId = incoming.chatId,
                        groupId = incoming.groupId, isVideo = incoming.isVideo,
                        isGroup = incoming.isGroup, outcome = CallOutcome.DECLINED,
                        durationSec = 0L, peerIds = listOf(incoming.callerId),
                        wasCaller = false, startedAtMillis = incoming.createdAtMillis,
                        endedAtMillis = System.currentTimeMillis()
                    )
                )
            }
            scheduleResetToIdle()
        }
        scope.launch {
            runCatching {
                val ref = db?.collection("calls")?.document(callId)
                    ?: return@runCatching
                val doc = ref.get().await()
                if (!doc.exists()) return@runCatching
                val groupId = doc.getString("groupId") ?: ""
                if (groupId.isEmpty()) {
                    ref.update(
                        mapOf(
                            "status" to "declined",
                            "endedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                } else {
                    stringList(doc.get("participants"))
                        .filter { it != myUid }
                        .forEach { toUid -> sendSignal(callId, myUid, toUid, "bye") }
                }
            }.onFailure { Log.w(TAG, "declineCall failed", it) }
        }
    }

    /**
     * Hangs up / leaves. 1-to-1 ends the call for both sides; in a
     * group it only leaves (bye to everyone) unless nobody else is
     * connected yet and I am the caller. Also dismisses an
     * ENDED/ERROR/INCOMING state (incoming = decline).
     */
    fun endCall() {
        val s = session
        if (s == null) {
            val current = _state.value
            if (current.phase == CallPhase.INCOMING_RINGING && current.incoming != null) {
                // myUid unknown here; caller side learns via status.
                scope.launch {
                    runCatching {
                        db?.collection("calls")
                            ?.document(current.incoming.callId)
                            ?.update(
                                mapOf(
                                    "status" to "declined",
                                    "endedAt" to FieldValue.serverTimestamp()
                                )
                            )?.await()
                    }
                }
                _state.value = CallState(phase = CallPhase.DECLINED)
                scheduleResetToIdle()
            } else {
                _state.value = CallState()
            }
            return
        }
        val connected = s.peers.values.any { it.connected }
        val outcome = when {
            connected || s.activeSinceMillis > 0L -> CallOutcome.COMPLETED
            s.wasCaller -> CallOutcome.CANCELLED
            else -> CallOutcome.DECLINED
        }
        val updateStatus = when {
            s.groupId.isEmpty() -> "ended"
            s.wasCaller && !connected -> "ended"
            else -> null // group leave: call continues without me
        }
        scope.launch {
            s.peerIds.forEach { toUid ->
                runCatching { sendSignal(s.callId, s.myUid, toUid, "bye") }
            }
        }
        teardown(s, outcome, updateStatus = updateStatus, error = null)
    }

    /** Clears an ENDED/DECLINED/MISSED/ERROR state back to IDLE. */
    fun reset() {
        if (session == null) _state.value = CallState()
    }

    fun toggleMute() {
        val s = session ?: return
        val muted = !_state.value.muted
        s.localAudioTrack?.setEnabled(!muted)
        _state.value = _state.value.copy(muted = muted)
    }

    fun toggleCamera() {
        val s = session ?: return
        if (!s.isVideo || s.localVideoTrack == null) return
        val on = !_state.value.cameraOn
        s.localVideoTrack?.setEnabled(on)
        _state.value = _state.value.copy(cameraOn = on)
    }

    fun flipCamera() {
        val s = session ?: return
        val capturer = s.capturer as? CameraVideoCapturer ?: return
        runCatching { capturer.switchCamera(null) }
        s.isFrontCamera = !s.isFrontCamera
        _state.value = _state.value.copy(isFrontCamera = s.isFrontCamera)
    }

    fun toggleSpeaker() = setSpeaker(!_state.value.speakerOn)

    fun setSpeaker(on: Boolean) {
        val s = session ?: return
        applyAudioRoute(s.context, on)
        _state.value = _state.value.copy(speakerOn = on)
    }

    // ------------------------------------------------------------------
    // Media setup
    // ------------------------------------------------------------------

    private fun hasPermission(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) ==
            PackageManager.PERMISSION_GRANTED

    private fun setupMedia(s: Session) {
        if (!factoryReady) {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(s.context)
                    .createInitializationOptions()
            )
            factoryReady = true
        }
        val eglBase = EglBase.create()
        s.eglBase = eglBase
        val factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(
                DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true)
            )
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
        s.factory = factory

        val audioConstraints = MediaConstraints().apply {
            optional.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            optional.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
            optional.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
        }
        val audioSource = factory.createAudioSource(audioConstraints)
        s.audioSource = audioSource
        s.localAudioTrack = factory.createAudioTrack("chatme-audio", audioSource)
            .apply { setEnabled(true) }

        var notice: String? = null
        if (s.isVideo) {
            if (hasPermission(s.context, Manifest.permission.CAMERA)) {
                runCatching { startCamera(s, factory, eglBase) }
                    .onFailure {
                        Log.w(TAG, "camera start failed", it)
                        notice = "Camera could not start — joined with voice only"
                    }
            } else {
                notice = "Camera permission missing — joined with voice only"
            }
        }

        applyAudioRoute(s.context, speaker = s.isVideo)
        _state.value = _state.value.copy(
            localVideoTrack = s.localVideoTrack,
            eglBaseContext = eglBase.eglBaseContext,
            cameraOn = s.localVideoTrack != null,
            isFrontCamera = s.isFrontCamera,
            error = notice
        )
    }

    private fun startCamera(s: Session, factory: PeerConnectionFactory, eglBase: EglBase) {
        val enumerator = Camera2Enumerator(s.context)
        val deviceNames = enumerator.deviceNames.toList()
        val front = deviceNames.firstOrNull { enumerator.isFrontFacing(it) }
        val chosen = front ?: deviceNames.firstOrNull()
            ?: throw IllegalStateException("No camera found")
        s.isFrontCamera = front != null && chosen == front
        val capturer = enumerator.createCapturer(chosen, null)
            ?: throw IllegalStateException("Could not open camera")
        val videoSource = factory.createVideoSource(false)
        val helper = SurfaceTextureHelper.create("ChatMeCapture", eglBase.eglBaseContext)
        capturer.initialize(helper, s.context, videoSource.capturerObserver)
        capturer.startCapture(1280, 720, 30)
        s.capturer = capturer
        s.surfaceHelper = helper
        s.videoSource = videoSource
        s.localVideoTrack = factory.createVideoTrack("chatme-video", videoSource)
            .apply { setEnabled(true) }
    }

    private fun applyAudioRoute(context: Context, speaker: Boolean) {
        runCatching {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audio.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val wanted = if (speaker) AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                else AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                val device = audio.availableCommunicationDevices
                    .firstOrNull { it.type == wanted }
                if (device != null) {
                    audio.setCommunicationDevice(device)
                } else {
                    @Suppress("DEPRECATION")
                    audio.isSpeakerphoneOn = speaker
                }
            } else {
                @Suppress("DEPRECATION")
                audio.isSpeakerphoneOn = speaker
            }
        }.onFailure { Log.w(TAG, "audio route failed", it) }
    }

    private fun restoreAudioRoute(context: Context) {
        runCatching {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audio.clearCommunicationDevice()
            }
            @Suppress("DEPRECATION")
            audio.isSpeakerphoneOn = false
            audio.mode = AudioManager.MODE_NORMAL
        }
    }

    // ------------------------------------------------------------------
    // Mesh + signaling
    // ------------------------------------------------------------------

    private fun joinMesh(s: Session) {
        s.peerIds.forEach { peerUid ->
            val peer = createPeer(s, peerUid)
            // Smaller uid offers; the other side waits for the signal.
            if (s.myUid < peerUid) createOffer(s, peer)
        }
        fetchPeerProfiles(s)
    }

    private fun createPeer(s: Session, peerUid: String): Peer {
        s.peers[peerUid]?.let { return it }
        val iceServers = listOf(
            "stun:stun.l.google.com:19302",
            "stun:stun1.l.google.com:19302",
            "stun:stun2.l.google.com:19302"
        ).map { PeerConnection.IceServer.builder(it).createIceServer() }
        val config = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            continualGatheringPolicy =
                PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        val factory = s.factory ?: throw IllegalStateException("Factory not ready")
        lateinit var peer: Peer
        val pc = factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED ->
                        scope.launch { onPeerConnected(s, peerUid) }
                    PeerConnection.IceConnectionState.FAILED ->
                        scope.launch { onPeerFailed(s, peerUid) }
                    else -> Unit
                }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidate(candidate: IceCandidate?) {
                candidate ?: return
                scope.launch {
                    runCatching {
                        sendSignal(
                            s.callId, s.myUid, peerUid, "ice",
                            candidate = candidate.sdp,
                            sdpMid = candidate.sdpMid ?: "",
                            sdpMLineIndex = candidate.sdpMLineIndex.toLong()
                        )
                    }
                }
            }
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {}
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(channel: org.webrtc.DataChannel?) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                val track = receiver?.track() as? VideoTrack ?: return
                scope.launch {
                    peer.remoteVideoTrack = track
                    refreshParticipants(s)
                }
            }
            override fun onRemoveTrack(receiver: RtpReceiver?) {}
            override fun onTrack(transceiver: RtpTransceiver?) {}
            override fun onConnectionChange(state: PeerConnection.PeerConnectionState?) {
                if (state == PeerConnection.PeerConnectionState.CONNECTED) {
                    scope.launch { onPeerConnected(s, peerUid) }
                } else if (state == PeerConnection.PeerConnectionState.FAILED) {
                    scope.launch { onPeerFailed(s, peerUid) }
                }
            }
        }) ?: throw IllegalStateException("Could not create peer connection")
        peer = Peer(peerUid, pc)
        s.peers[peerUid] = peer
        s.localAudioTrack?.let { pc.addTrack(it, listOf("chatme-stream")) }
        s.localVideoTrack?.let { pc.addTrack(it, listOf("chatme-stream")) }
        return peer
    }

    private fun createOffer(s: Session, peer: Peer) {
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(
                MediaConstraints.KeyValuePair(
                    "OfferToReceiveVideo", if (s.isVideo) "true" else "false"
                )
            )
        }
        peer.pc.createOffer(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                sdp ?: return
                peer.pc.setLocalDescription(SimpleSdpObserver(), sdp)
                scope.launch {
                    runCatching {
                        sendSignal(s.callId, s.myUid, peer.uid, "offer", sdp = sdp.description)
                    }.onFailure { Log.w(TAG, "offer send failed", it) }
                }
            }
            override fun onSetSuccess() {}
            override fun onCreateFailure(error: String?) {
                Log.w(TAG, "createOffer failed: $error")
            }
            override fun onSetFailure(error: String?) {}
        }, constraints)
    }

    private fun createAnswer(s: Session, peer: Peer) {
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(
                MediaConstraints.KeyValuePair(
                    "OfferToReceiveVideo", if (s.isVideo) "true" else "false"
                )
            )
        }
        peer.pc.createAnswer(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                sdp ?: return
                peer.pc.setLocalDescription(SimpleSdpObserver(), sdp)
                scope.launch {
                    runCatching {
                        sendSignal(s.callId, s.myUid, peer.uid, "answer", sdp = sdp.description)
                    }.onFailure { Log.w(TAG, "answer send failed", it) }
                }
            }
            override fun onSetSuccess() {}
            override fun onCreateFailure(error: String?) {
                Log.w(TAG, "createAnswer failed: $error")
            }
            override fun onSetFailure(error: String?) {}
        }, constraints)
    }

    private class SimpleSdpObserver(
        private val onSet: (() -> Unit)? = null
    ) : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription?) {}
        override fun onSetSuccess() { onSet?.invoke() }
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) {
            Log.w(TAG, "setDescription failed: $error")
        }
    }

    private suspend fun sendSignal(
        callId: String,
        fromUid: String,
        toUid: String,
        type: String,
        sdp: String = "",
        candidate: String = "",
        sdpMid: String = "",
        sdpMLineIndex: Long = 0L
    ) {
        val firestore = db ?: return
        firestore.collection("calls").document(callId)
            .collection("signals").document()
            .set(
                hashMapOf<String, Any?>(
                    "fromUid" to fromUid,
                    "toUid" to toUid,
                    "type" to type,
                    "sdp" to sdp,
                    "candidate" to candidate,
                    "sdpMid" to sdpMid,
                    "sdpMLineIndex" to sdpMLineIndex,
                    "createdAt" to FieldValue.serverTimestamp()
                )
            ).await()
    }

    private fun listenToCall(s: Session) {
        val callRef = db?.collection("calls")?.document(s.callId)
            ?: return
        s.callDocListener = callRef.addSnapshotListener { doc, error ->
            if (error != null || doc == null || !doc.exists()) return@addSnapshotListener
            when (doc.getString("status")) {
                "declined" -> if (s.groupId.isEmpty()) {
                    scope.launch {
                        teardown(s, CallOutcome.DECLINED, updateStatus = null, error = null)
                    }
                }
                "missed" -> scope.launch {
                    teardown(s, CallOutcome.MISSED, updateStatus = null, error = null)
                }
                "ended" -> scope.launch {
                    val outcome = if (s.activeSinceMillis > 0L) CallOutcome.COMPLETED
                    else if (s.wasCaller) CallOutcome.CANCELLED else CallOutcome.DECLINED
                    teardown(s, outcome, updateStatus = null, error = null)
                }
            }
        }
        s.signalsListener = callRef.collection("signals")
            .whereEqualTo("toUid", s.myUid)
            .addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) {
                    if (error != null) Log.w(TAG, "signals listener error", error)
                    return@addSnapshotListener
                }
                val fresh = snapshot.documents
                    .filter { it.id !in s.processedSignalIds }
                    .sortedBy {
                        it.getTimestamp("createdAt")?.toDate()?.time ?: Long.MAX_VALUE
                    }
                if (fresh.isEmpty()) return@addSnapshotListener
                fresh.forEach { s.processedSignalIds.add(it.id) }
                scope.launch {
                    s.signalMutex.withLock {
                        fresh.forEach { doc ->
                            runCatching { handleSignal(s, doc.data ?: emptyMap()) }
                                .onFailure { Log.w(TAG, "signal handling failed", it) }
                            // Best-effort cleanup of consumed signals.
                            runCatching { doc.reference.delete() }
                        }
                    }
                }
            }
    }

    private fun handleSignal(s: Session, data: Map<String, Any?>) {
        if (s.tornDown) return
        val fromUid = data["fromUid"] as? String ?: return
        if (fromUid == s.myUid || fromUid !in s.peerIds) return
        when (data["type"] as? String) {
            "offer" -> {
                val sdp = data["sdp"] as? String ?: return
                val peer = createPeer(s, fromUid)
                peer.pc.setRemoteDescription(
                    SimpleSdpObserver {
                        peer.remoteDescSet = true
                        flushPendingIce(peer)
                        createAnswer(s, peer)
                    },
                    SessionDescription(SessionDescription.Type.OFFER, sdp)
                )
            }
            "answer" -> {
                val sdp = data["sdp"] as? String ?: return
                val peer = s.peers[fromUid] ?: return
                peer.pc.setRemoteDescription(
                    SimpleSdpObserver {
                        peer.remoteDescSet = true
                        flushPendingIce(peer)
                    },
                    SessionDescription(SessionDescription.Type.ANSWER, sdp)
                )
            }
            "ice" -> {
                val candidate = data["candidate"] as? String ?: return
                if (candidate.isBlank()) return
                val ice = IceCandidate(
                    data["sdpMid"] as? String ?: "",
                    (data["sdpMLineIndex"] as? Number)?.toInt() ?: 0,
                    candidate
                )
                val peer = s.peers[fromUid] ?: createPeer(s, fromUid)
                if (peer.remoteDescSet) peer.pc.addIceCandidate(ice)
                else peer.pendingIce.add(ice)
            }
            "bye" -> onPeerLeft(s, fromUid)
        }
    }

    private fun flushPendingIce(peer: Peer) {
        peer.pendingIce.forEach { runCatching { peer.pc.addIceCandidate(it) } }
        peer.pendingIce.clear()
    }

    // ------------------------------------------------------------------
    // Peer lifecycle
    // ------------------------------------------------------------------

    private fun onPeerConnected(s: Session, peerUid: String) {
        if (s.tornDown) return
        val peer = s.peers[peerUid] ?: return
        if (peer.connected) return
        peer.connected = true
        s.ringTimeoutJob?.cancel()
        if (s.activeSinceMillis == 0L) {
            s.activeSinceMillis = System.currentTimeMillis()
            startTimer(s)
            if (s.wasCaller) {
                scope.launch {
                    runCatching {
                        db?.collection("calls")?.document(s.callId)
                            ?.update("status", "active")?.await()
                    }
                }
            }
        }
        _state.value = _state.value.copy(phase = CallPhase.ACTIVE, error = null)
        refreshParticipants(s)
    }

    private fun onPeerFailed(s: Session, peerUid: String) {
        if (s.tornDown) return
        Log.w(TAG, "peer connection failed: $peerUid")
        val anyConnected = s.peers.values.any { it.connected }
        if (s.groupId.isEmpty() && !anyConnected) {
            teardown(
                s, CallOutcome.FAILED, updateStatus = "ended",
                error = "Could not connect. This can happen on some networks " +
                    "because ChatMe calls use public STUN only (no TURN relay)."
            )
        } else {
            // Group: drop the failed peer, keep the rest of the mesh.
            s.peers.remove(peerUid)?.let { runCatching { it.pc.close() } }
            refreshParticipants(s, leftUids = setOf(peerUid))
        }
    }

    private fun onPeerLeft(s: Session, peerUid: String) {
        if (s.tornDown) return
        s.peers.remove(peerUid)?.let { runCatching { it.pc.close() } }
        if (s.groupId.isEmpty()) {
            val outcome = if (s.activeSinceMillis > 0L) CallOutcome.COMPLETED
            else CallOutcome.DECLINED
            teardown(s, outcome, updateStatus = null, error = null)
        } else {
            refreshParticipants(s, leftUids = setOf(peerUid))
            if (s.peers.isEmpty() && s.activeSinceMillis > 0L) {
                teardown(s, CallOutcome.COMPLETED, updateStatus = "ended", error = null)
            }
        }
    }

    private fun startRingTimeout(s: Session) {
        s.ringTimeoutJob?.cancel()
        s.ringTimeoutJob = scope.launch {
            delay(CALL_RING_TIMEOUT_MS)
            if (s.tornDown || s.activeSinceMillis > 0L) return@launch
            if (s.peers.values.any { it.connected }) return@launch
            // Nobody connected in time.
            teardown(
                s, CallOutcome.MISSED,
                updateStatus = if (s.wasCaller) "missed" else null,
                error = null
            )
        }
    }

    private fun startTimer(s: Session) {
        s.timerJob?.cancel()
        s.timerJob = scope.launch {
            while (!s.tornDown && s.activeSinceMillis > 0L) {
                val sec = (System.currentTimeMillis() - s.activeSinceMillis) / 1000L
                if (_state.value.callId == s.callId) {
                    _state.value = _state.value.copy(durationSec = sec)
                }
                delay(1000L)
            }
        }
    }

    // ------------------------------------------------------------------
    // Participants / profiles
    // ------------------------------------------------------------------

    private fun publishParticipants(
        s: Session,
        names: Map<String, String>,
        images: Map<String, String>
    ) {
        val self = CallParticipant(
            uid = s.myUid, name = s.myName, imageUrl = s.myImage,
            isSelf = true, isConnected = true
        )
        val others = s.peerIds.map { uid ->
            CallParticipant(
                uid = uid, name = names[uid] ?: "",
                imageUrl = images[uid] ?: ""
            )
        }
        _state.value = _state.value.copy(participants = listOf(self) + others)
    }

    private fun refreshParticipants(s: Session, leftUids: Set<String> = emptySet()) {
        if (_state.value.callId != s.callId) return
        val updated = _state.value.participants.map { p ->
            when {
                p.isSelf -> p
                p.uid in leftUids -> p.copy(
                    isConnected = false, hasLeft = true, videoTrack = null
                )
                else -> {
                    val peer = s.peers[p.uid]
                    p.copy(
                        isConnected = peer?.connected ?: p.isConnected,
                        videoTrack = peer?.remoteVideoTrack ?: p.videoTrack
                    )
                }
            }
        }
        _state.value = _state.value.copy(participants = updated)
    }

    /** Fills in missing names/photos from users/{uid} (best-effort). */
    private fun fetchPeerProfiles(s: Session) {
        val missing = _state.value.participants
            .filter { !it.isSelf && (it.name.isBlank() || it.imageUrl.isBlank()) }
            .map { it.uid }
        missing.forEach { uid ->
            scope.launch {
                val doc = runCatching {
                    db?.collection("users")?.document(uid)?.get()?.await()
                }.getOrNull() ?: return@launch
                if (!doc.exists() || _state.value.callId != s.callId) return@launch
                val name = doc.getString("fullName") ?: ""
                val image = doc.getString("profileImage") ?: ""
                _state.value = _state.value.copy(
                    participants = _state.value.participants.map { p ->
                        if (p.uid == uid) p.copy(
                            name = p.name.ifBlank { name },
                            imageUrl = p.imageUrl.ifBlank { image }
                        ) else p
                    }
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // Teardown
    // ------------------------------------------------------------------

    private fun teardown(
        s: Session,
        outcome: CallOutcome,
        updateStatus: String?,
        error: String?
    ) {
        if (s.tornDown) return
        s.tornDown = true
        if (session === s) session = null
        s.ringTimeoutJob?.cancel()
        s.timerJob?.cancel()
        s.callDocListener?.remove()
        s.signalsListener?.remove()

        val durationSec = if (s.activeSinceMillis > 0L) {
            (System.currentTimeMillis() - s.activeSinceMillis) / 1000L
        } else 0L

        if (updateStatus != null) {
            scope.launch {
                runCatching {
                    db?.collection("calls")?.document(s.callId)?.update(
                        mapOf(
                            "status" to updateStatus,
                            "endedAt" to FieldValue.serverTimestamp()
                        )
                    )?.await()
                }
                cleanupMySignals(s)
            }
        } else {
            scope.launch { cleanupMySignals(s) }
        }

        s.peers.values.forEach { peer ->
            runCatching { peer.pc.close() }
            runCatching { peer.pc.dispose() }
        }
        s.peers.clear()
        runCatching { s.capturer?.stopCapture() }
        runCatching { s.capturer?.dispose() }
        runCatching { s.surfaceHelper?.dispose() }
        runCatching { s.localVideoTrack?.dispose() }
        runCatching { s.localAudioTrack?.dispose() }
        runCatching { s.videoSource?.dispose() }
        runCatching { s.audioSource?.dispose() }
        runCatching { s.factory?.dispose() }
        runCatching { s.eglBase?.release() }
        restoreAudioRoute(s.context)

        if (!s.logEmitted) {
            s.logEmitted = true
            emitLog(
                CallLogEvent(
                    callId = s.callId, chatId = s.chatId, groupId = s.groupId,
                    isVideo = s.isVideo, isGroup = s.groupId.isNotEmpty(),
                    outcome = outcome, durationSec = durationSec,
                    peerIds = s.peerIds, wasCaller = s.wasCaller,
                    startedAtMillis = s.startedAtMillis,
                    endedAtMillis = System.currentTimeMillis()
                )
            )
        }

        val phase = when {
            error != null -> CallPhase.ERROR
            outcome == CallOutcome.MISSED -> CallPhase.MISSED
            outcome == CallOutcome.DECLINED -> CallPhase.DECLINED
            else -> CallPhase.ENDED
        }
        _state.value = _state.value.copy(
            phase = phase,
            durationSec = durationSec,
            error = error,
            localVideoTrack = null,
            eglBaseContext = null,
            cameraOn = false,
            participants = _state.value.participants.map {
                it.copy(isConnected = false, videoTrack = null)
            }
        )
        if (phase != CallPhase.ERROR) scheduleResetToIdle()
    }

    /** Deletes signals I sent (best-effort; rules may or may not allow). */
    private suspend fun cleanupMySignals(s: Session) {
        runCatching {
            val mine = db?.collection("calls")?.document(s.callId)
                ?.collection("signals")
                ?.whereEqualTo("fromUid", s.myUid)
                ?.get()?.await() ?: return@runCatching
            mine.documents.forEach { runCatching { it.reference.delete() } }
        }
    }

    private fun scheduleResetToIdle() {
        val callId = _state.value.callId
        scope.launch {
            delay(2500L)
            if (session == null && _state.value.callId == callId &&
                _state.value.phase in setOf(
                    CallPhase.ENDED, CallPhase.DECLINED, CallPhase.MISSED
                )
            ) {
                _state.value = CallState()
            }
        }
    }

    private fun setError(message: String) {
        if (session == null) {
            _state.value = CallState(phase = CallPhase.ERROR, error = message)
        } else {
            _state.value = _state.value.copy(error = message)
        }
    }

    private fun emitLog(event: CallLogEvent) {
        _callLogEvents.tryEmit(event)
        runCatching { onCallLog?.invoke(event) }
    }

    private fun stringList(value: Any?): List<String> =
        (value as? List<*>)?.filterIsInstance<String>() ?: emptyList()
}
