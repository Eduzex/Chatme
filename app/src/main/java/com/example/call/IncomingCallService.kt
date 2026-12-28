package com.example.call

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.util.ChatNotificationManager
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration

/**
 * WhatsApp-style incoming call: foreground service owning the ringing
 * notification (CallStyle Answer/Decline, full-screen intent when
 * locked/closed, heads-up in use), ringtone + vibration, and stopping
 * on answer / decline / caller cancel / 45s timeout. The Firestore
 * call-doc listener is what stops ringing on every device when the
 * call state changes anywhere.
 */
class IncomingCallService : Service() {

    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private var registration: ListenerRegistration? = null
    private var callId: String = ""
    private var callerName: String = "ChatMe"
    private var callerId: String = ""
    private var chatId: String = ""
    private var groupId: String = ""
    private var isVideo: Boolean = false
    private var handledByUser: Boolean = false
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { onRingTimeout() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DECLINE -> {
                handledByUser = true
                val uid = Firebase.auth.currentUser?.uid
                if (uid != null && callId.isNotBlank()) {
                    CallManager.declineCall(callId, uid)
                    MissedCallNotifier.recordOutcome(
                        this, callId, callerId, callerName, isVideo, "declined"
                    )
                }
                stopRinging()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_ANSWERED -> {
                handledByUser = true
                stopRinging()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopRinging()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        callId = intent?.getStringExtra(EXTRA_CALL_ID).orEmpty()
        if (callId.isBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }
        callerName = intent?.getStringExtra(EXTRA_CALLER_NAME)
            ?.ifBlank { null } ?: "ChatMe"
        callerId = intent?.getStringExtra(EXTRA_CALLER_ID).orEmpty()
        chatId = intent?.getStringExtra(EXTRA_CHAT_ID).orEmpty()
        groupId = intent?.getStringExtra(EXTRA_GROUP_ID).orEmpty()
        isVideo = intent?.getBooleanExtra(EXTRA_IS_VIDEO, false) ?: false
        handledByUser = false

        ChatNotificationManager.init(this)
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.w(TAG, "startForeground failed", e)
            stopSelf()
            return START_NOT_STICKY
        }
        startRinging()
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, CALL_RING_TIMEOUT_MS)
        listenForCallEnd()
        return START_NOT_STICKY
    }

    private fun buildNotification(): Notification {
        val answerIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            putExtra("type", "call")
            putExtra("callId", callId)
            putExtra("callAction", "answer")
            putExtra("chatId", chatId)
            putExtra("groupId", groupId)
            putExtra("senderId", callerId)
            putExtra("senderName", callerName)
            putExtra("isVideo", isVideo.toString())
        }
        val answerPi = PendingIntent.getActivity(
            this, callId.hashCode(), answerIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val declinePi = PendingIntent.getService(
            this, callId.hashCode() + 1,
            Intent(this, IncomingCallService::class.java)
                .setAction(ACTION_DECLINE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val person = Person.Builder().setName(callerName).setImportant(true).build()
        val builder = NotificationCompat.Builder(
            this, ChatNotificationManager.CHANNEL_CALLS
        )
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(callerName)
            .setContentText(
                if (isVideo) "Incoming video call" else "Incoming voice call"
            )
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setAutoCancel(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setStyle(
                NotificationCompat.CallStyle.forIncomingCall(
                    person, declinePi, answerPi
                )
            )
            .setContentIntent(answerPi)
        // Android 14+: full-screen only if the user granted it in
        // system settings; otherwise this stays a heads-up call
        // notification (still Answer/Decline).
        val nm = getSystemService(NotificationManager::class.java)
        val canFullScreen = Build.VERSION.SDK_INT < 34 ||
            nm?.canUseFullScreenIntent() == true
        if (canFullScreen) builder.setFullScreenIntent(answerPi, true)
        return builder.build()
    }

    private fun startRinging() {
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ringtone = RingtoneManager.getRingtone(this, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                if (Build.VERSION.SDK_INT >= 28) isLooping = true
                play()
            }
        } catch (e: Exception) {
            Log.w(TAG, "ringtone failed", e)
        }
        try {
            vibrator = if (Build.VERSION.SDK_INT >= 31) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            val pattern = longArrayOf(0, 800, 400, 800, 400)
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator?.vibrate(
                    VibrationEffect.createWaveform(pattern, 0)
                )
            } else {
                @Suppress("DEPRECATION") vibrator?.vibrate(pattern, 0)
            }
        } catch (e: Exception) {
            Log.w(TAG, "vibration failed", e)
        }
    }

    private fun listenForCallEnd() {
        registration?.remove()
        try {
            val db = FirebaseFirestore.getInstance(
                com.google.firebase.FirebaseApp.getInstance(), DATABASE_ID
            )
            registration = db.collection("calls").document(callId)
                .addSnapshotListener { snap, _ ->
                    val status = snap?.getString("status")
                    if (snap != null && status != null && status != "ringing") {
                        // Answered/declined/cancelled/ended anywhere:
                        // stop ringing here too. Missed-call handling
                        // (fix 3) decides the alert from status.
                        if (!handledByUser && status != "active") {
                            onCallEndedWithoutAnswer(status)
                        }
                        stopRinging()
                        stopSelf()
                    }
                }
        } catch (e: Exception) {
            Log.w(TAG, "call listener failed", e)
        }
    }

    private fun onRingTimeout() {
        if (!handledByUser) onCallEndedWithoutAnswer("missed")
        stopRinging()
        stopSelf()
    }

    /** Overridden behaviour lives in MissedCallNotifier (fix 3). */
    private fun onCallEndedWithoutAnswer(status: String) {
        MissedCallNotifier.onUnanswered(
            context = this, callId = callId, callerId = callerId,
            callerName = callerName, chatId = chatId, groupId = groupId,
            isVideo = isVideo, status = status
        )
    }

    private fun stopRinging() {
        handler.removeCallbacks(timeout)
        registration?.remove()
        registration = null
        try { ringtone?.stop() } catch (_: Exception) { }
        ringtone = null
        try { vibrator?.cancel() } catch (_: Exception) { }
        vibrator = null
    }

    override fun onDestroy() {
        stopRinging()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "IncomingCallSvc"
        const val NOTIFICATION_ID = 77001
        private const val DATABASE_ID =
            "ai-studio-android-linkupme-9f4a3d63-2a12-4b2c-942b-91e9656b23a5"
        const val ACTION_DECLINE = "com.example.call.ACTION_DECLINE"
        const val ACTION_ANSWERED = "com.example.call.ACTION_ANSWERED"
        const val ACTION_STOP = "com.example.call.ACTION_STOP"
        private const val EXTRA_CALL_ID = "callId"
        private const val EXTRA_CALLER_NAME = "callerName"
        private const val EXTRA_CALLER_ID = "callerId"
        private const val EXTRA_CHAT_ID = "chatId"
        private const val EXTRA_GROUP_ID = "groupId"
        private const val EXTRA_IS_VIDEO = "isVideo"

        fun start(context: Context, data: Map<String, String>): Boolean {
            val callId = data["callId"]?.ifBlank { null } ?: return false
            val intent = Intent(context, IncomingCallService::class.java).apply {
                putExtra(EXTRA_CALL_ID, callId)
                putExtra(EXTRA_CALLER_NAME, data["senderName"] ?: "ChatMe")
                putExtra(EXTRA_CALLER_ID, data["callerId"] ?: data["senderId"] ?: "")
                putExtra(EXTRA_CHAT_ID, data["chatId"] ?: "")
                putExtra(EXTRA_GROUP_ID, data["groupId"] ?: "")
                putExtra(EXTRA_IS_VIDEO, data["isVideo"] == "true")
            }
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (e: Exception) {
                Log.w(TAG, "startForegroundService failed", e)
                false
            }
        }

        /** Set when Answer was tapped on the ringing notification. */
        @Volatile var pendingAnswerCallId: String? = null
        @Volatile var pendingCallback: Array<String>? = null // chatId,groupId,peerId,peerName,isVideo

        fun stop(context: Context, action: String = ACTION_STOP) {
            try {
                context.startService(
                    Intent(context, IncomingCallService::class.java)
                        .setAction(action)
                )
            } catch (_: Exception) {
            }
        }
    }
}
