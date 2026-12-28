package com.example.data.util

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.repository.UserRepository
import com.google.firebase.auth.auth
import com.google.firebase.Firebase
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ChatMeMessagingService : FirebaseMessagingService() {

    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.IO + job)

    companion object {
        private const val TAG = "ChatMeFCM"

        // One channel set shared with the Firestore listener path
        // (audit B13/W8): no duplicate channels in system settings.
        const val CHANNEL_CHAT = ChatNotificationManager.CHANNEL_CHATS
        const val CHANNEL_FRIENDS = ChatNotificationManager.CHANNEL_FRIENDS
        const val CHANNEL_GROUPS = ChatNotificationManager.CHANNEL_GROUPS
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d(TAG, "FCM token refreshed")
        if (Firebase.auth.currentUser != null) {
            scope.launch {
                try {
                    UserRepository(applicationContext).updateFcmToken(token)
                } catch (e: Exception) {
                    Log.w(TAG, "FCM token update failed")
                }
            }
        } else {
            // Logged out: keep the token so the next login can register it
            // instead of dropping it (audit B16). Login code should read
            // and clear "pending_fcm_token" from chatme_batchc_prefs.
            try {
                getSharedPreferences("chatme_batchc_prefs", MODE_PRIVATE)
                    .edit().putString("pending_fcm_token", token).apply()
            } catch (_: Exception) {
            }
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        val notifEnabled = getSharedPreferences("chatme_batchc_prefs", MODE_PRIVATE)
            .getBoolean("notifications_enabled", true)
        if (!notifEnabled) return
        // Never log payload content: titles/bodies/chat ids are private
        // (audit S14).
        if (remoteMessage.data.isNotEmpty()) {
            handleDataMessage(remoteMessage.data)
            return
        }
        // Notification-payload push reaching the service means the app is
        // in the foreground (system shows it itself in background); show
        // it through the same dedupe/masking path instead of dropping it.
        remoteMessage.notification?.let { notification ->
            handleDataMessage(
                mapOf(
                    "type" to "message",
                    "title" to (notification.title ?: getString(R.string.app_name)),
                    "body" to (notification.body ?: "")
                )
            )
        }
    }

    private fun handleDataMessage(data: Map<String, String>) {
        // Signed out: never show stale pushes.
        val currentUid = Firebase.auth.currentUser?.uid ?: return
        // Bound to the current account (audit S15): if the push names a
        // recipient and it is not the signed-in user, drop it.
        val recipientId = data["recipientId"] ?: data["targetUserId"]
            ?: data["receiverId"]
        if (!recipientId.isNullOrBlank() && recipientId != currentUid) return

        val type = data["type"] ?: "message"
        val chatId = data["chatId"]
        val groupId = data["groupId"]
        val senderId = data["senderId"]
        val conversationId = chatId ?: groupId
        // v1.7 mute: silent for muted chats (calls still ring).
        if (type != "call" && !conversationId.isNullOrBlank() &&
            V17Prefs.isMuted(this, conversationId)
        ) return
        val locked = ChatNotificationManager.isConversationLocked(
            this, conversationId
        )
        val encrypted = data["encrypted"] == "true" ||
            (data["body"] ?: "").startsWith("🔒")

        // Sender identity for the MessagingStyle avatar. New senders
        // include senderName; older payloads only had it inside the
        // title ("New message from X" / "Group: X"), so parse that as
        // a fallback instead of showing a nameless notification.
        val rawTitle = data["title"]?.ifBlank { null }
        val senderName = when {
            locked -> "ChatMe"
            else -> data["senderName"]?.ifBlank { null }
                ?: rawTitle?.let { t ->
                    val stripped = t.removePrefix("New message from ")
                        .removePrefix("New photo from ")
                    // Group titles are "GroupName: SenderName".
                    if (stripped == t && t.contains(": ")) {
                        t.substringAfter(": ")
                    } else {
                        stripped
                    }
                }?.ifBlank { null }
                ?: getString(R.string.app_name)
        }
        val isGroup = type == "group_message" || groupId != null
        val conversationTitle = when {
            locked -> null
            isGroup -> data["groupName"]?.ifBlank { null }
                ?: rawTitle?.substringBefore(": ")?.ifBlank { null }
            else -> null
        }
        val title = when {
            locked -> "ChatMe"
            isGroup -> conversationTitle ?: senderName
            type == "friend_request" || type == "friend_request_accepted" ->
                rawTitle ?: senderName
            else -> senderName
        }
        val body = when {
            locked || encrypted -> "🔒 New message"
            else -> ChatNotificationManager.notificationPreview(
                this, conversationId, data["body"] ?: ""
            )
        }

        val channelId = when (type) {
            "friend_request", "friend_request_accepted" -> CHANNEL_FRIENDS
            "group_message" -> CHANNEL_GROUPS
            "call" -> ChatNotificationManager.CHANNEL_CALLS
            else -> CHANNEL_CHAT
        }

        // Shared claim: suppresses self-messages, the foreground-open
        // conversation, and duplicates already posted by the Firestore
        // listener path for the same message (audit B13/B14).
        if (type == "call") {
            // Ringing is owned by the foreground service (CallStyle,
            // ringtone, 45s timeout). Fall back to a plain
            // notification only if the service cannot start.
            if (com.example.call.IncomingCallService.start(this, data)) return
        }
        val claimed = type == "call" ||
            ChatNotificationManager.claimMessageNotification(
            messageId = data["messageId"],
            chatId = chatId,
            groupId = groupId,
            senderId = senderId,
            currentUid = currentUid
        )
        if (!claimed) return

        showNotification(
            title, body, channelId, data, locked,
            senderName, conversationTitle, isGroup
        )
    }

    private fun showNotification(
        title: String,
        body: String,
        channelId: String,
        data: Map<String, String>,
        locked: Boolean,
        senderName: String,
        conversationTitle: String?,
        isGroup: Boolean
    ) {
        // Channels are created once, with descriptions/sound/vibration,
        // by ChatNotificationManager.
        ChatNotificationManager.init(this)

        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            // Deep-link extras only; never forward sender image/name for a
            // locked chat.
            data.forEach { (key, value) ->
                if (locked && (key == "senderImage" || key == "senderName" ||
                        key == "groupName" || key == "groupImage")
                ) {
                    putExtra(key, "")
                } else {
                    putExtra(key, value)
                }
            }
        }

        val requestKey = data["chatId"] ?: data["groupId"]
            ?: data["requestId"] ?: data["type"] ?: title
        val pendingIntent = PendingIntent.getActivity(
            this, requestKey.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val defaultSoundUri = RingtoneManager.getDefaultUri(
            RingtoneManager.TYPE_NOTIFICATION
        )

        val senderImage = if (locked) null else data["senderImage"]
        fun buildBuilder(onlyAlertOnce: Boolean): NotificationCompat.Builder {
            val builder = NotificationCompat.Builder(this, channelId)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(title)
                .setContentText(body)
                // Sender name + profile pic (cached, else initials):
                // this is what renders when the app is killed and a
                // data message wakes this service.
                .setStyle(
                    ChatNotificationManager.messagingStyle(
                        this, senderName, senderImage, data["senderId"],
                        body, conversationTitle, isGroup
                    )
                )
                .setAutoCancel(true)
                .setSound(defaultSoundUri)
                .setVibrate(longArrayOf(0, 250, 150, 250))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(
                    if (data["type"] == "call") NotificationCompat.CATEGORY_CALL
                    else NotificationCompat.CATEGORY_MESSAGE
                )
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setOnlyAlertOnce(onlyAlertOnce)
                .setContentIntent(pendingIntent)
            if (data["type"] == "call") {
                builder.setFullScreenIntent(pendingIntent, true)
                builder.setOngoing(true)
                builder.setTimeoutAfter(45_000L)
            }
            ChatNotificationManager.cachedAvatarBitmap(this, senderImage)
                ?.let {
                    builder.setLargeIcon(
                        ChatNotificationManager.circularBitmap(it)
                    )
                }
            return builder
        }

        val notificationManager =
            getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
        val notificationId = requestKey.hashCode()

        // Post immediately; the large icon (if any) updates the same
        // notification afterwards without re-alerting, so a slow image
        // fetch can never delay or lose the notification (audit W3).
        try {
            notificationManager.notify(notificationId, buildBuilder(false).build())
        } catch (e: SecurityException) {
            Log.w(TAG, "Notification permission not granted")
            return
        }

        // Post already happened above with cached pic/initials; fetch
        // + cache the real profile pic and update silently, so a slow
        // image can never delay or lose the notification.
        if (!senderImage.isNullOrBlank() &&
            ChatNotificationManager.cachedAvatarBitmap(this, senderImage) == null
        ) {
            scope.launch {
                if (ChatNotificationManager.fetchAvatarBitmap(
                        applicationContext, senderImage
                    ) != null
                ) {
                    try {
                        notificationManager.notify(
                            notificationId, buildBuilder(true).build()
                        )
                    } catch (e: SecurityException) {
                        Log.w(TAG, "Notification permission not granted")
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        job.cancel()
    }

}
